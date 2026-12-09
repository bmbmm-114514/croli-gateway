package com.croli.gateway;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 每日签到与任务。
 *
 * 跟网关用的是两套凭据：
 *     调模型  -> csk_ + 设备私钥
 *     签到积分 -> Clerk access_token
 *
 * 每天能拿：
 *     POST /credits/v1/ops/checkin          +100（连续签到有额外奖励）
 *     首聊 daily-first-chat                  +200（要先真发一条对话，再上报事件）
 *
 * 这里不做后台定时 —— 打开 App 时如果今天没签过就跑一次。
 * 不依赖 WorkManager / AlarmManager，不会被电池优化杀掉。
 */
public final class Daily {

    private static final String CREDITS = "https://ds.croli.net/credits";
    private static final String TOKEN_URL = "https://clerk.croli.net/oauth/token";
    private static final String CLIENT_ID = "znV4SkcUsY1AektQ";
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 17; 25102RK69C) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/157.0.0.0 Mobile Safari/537.36";

    private static final String[] CHAT_MODELS = {
            "gpt-6.1-sol", "gpt-5.6-luna", "DeepSeek-V4.1-Flash"
    };

    /** 一次运行的结果。 */
    public static final class Report {
        public int balanceBefore = -1;
        public int balanceAfter = -1;
        public int checkedIn;      // 签到得的分
        public int firstChat;      // 首聊得的分
        public int claimed;        // 领取得的分
        public boolean alreadyDone;
        public String error = "";

        public int gained() {
            if (balanceBefore >= 0 && balanceAfter >= 0) {
                return balanceAfter - balanceBefore;
            }
            return checkedIn + firstChat + claimed;
        }

        public String summary() {
            if (!error.isEmpty()) return error;
            if (alreadyDone && gained() == 0) return "今天已经签过了";
            StringBuilder sb = new StringBuilder();
            if (checkedIn > 0) sb.append("签到 +").append(checkedIn).append("  ");
            if (firstChat > 0) sb.append("首聊 +").append(firstChat).append("  ");
            if (claimed > 0) sb.append("领取 +").append(claimed).append("  ");
            if (sb.length() == 0) sb.append("没有新增积分");
            return sb.toString().trim();
        }
    }

    // ------------------------------------------------------------ 入口

    /** 今天签过没有（本地记录，跟服务端可能不同步，仅供参考）。 */
    public static boolean doneToday(Context ctx) {
        String last = Prefs.lastCheckin(ctx);
        return last != null && last.equals(today());
    }

    public static void markDone(Context ctx) {
        Prefs.setLastCheckin(ctx, today());
    }

    private static String today() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(new java.util.Date());
    }

    /** 跑一遍签到 + 首聊 + 领取。阻塞，别在主线程调。 */
    public static Report run(Context ctx, boolean skipIfDone) {
        Report r = new Report();

        Creds c = Creds.load(ctx);
        String token = c.accessToken;
        if (token == null || token.isEmpty()) {
            r.error = "没有 access_token，先登录一次";
            return r;
        }

        // token 快过期就先刷
        if (c.expiresAt > 0 && c.expiresAt - 120 < System.currentTimeMillis() / 1000) {
            String t2 = refresh(ctx, c);
            if (t2 != null) token = t2;
        }

        int st = 0;
        JSONObject d;

        r.balanceBefore = balance(token);

        if (skipIfDone && doneToday(ctx)) {
            r.alreadyDone = true;
            r.balanceAfter = r.balanceBefore;
            return r;
        }

        // 1) 签到
        Object[] res = call(token, "/v1/ops/checkin", "POST", new JSONObject());
        st = (Integer) res[0];
        d = (JSONObject) res[1];
        if (st == 401) {
            String t2 = refresh(ctx, Creds.load(ctx));
            if (t2 != null) {
                token = t2;
                res = call(token, "/v1/ops/checkin", "POST", new JSONObject());
                st = (Integer) res[0];
                d = (JSONObject) res[1];
            }
        }
        if (st == 200) {
            if (d.optBoolean("alreadyCheckedIn", false)) {
                r.alreadyDone = true;
            } else {
                r.checkedIn = d.optInt("creditsAwarded", 0);
            }
        }

        // 2) 首聊
        r.firstChat = firstChat(ctx, token);

        // 3) 领取
        r.claimed = claimAll(token);

        r.balanceAfter = balance(token);
        markDone(ctx);
        return r;
    }

    // ------------------------------------------------------------ 各动作

    public static int balance(String token) {
        Object[] res = call(token, "/v1/account/balance", "GET", null);
        if ((Integer) res[0] != 200) return -1;
        return ((JSONObject) res[1]).optInt("balance", -1);
    }

    /** 发一条最小对话，再上报 agent_turn_completed，拿 +200。 */
    private static int firstChat(Context ctx, String token) {
        Object[] home0 = call(token, "/v1/ops/home", "GET", null);
        if ((Integer) home0[0] != 200) return 0;
        JSONObject home = (JSONObject) home0[1];

        JSONObject task = findTask(home, "daily-first-chat");
        if (task == null) return 0;
        if ("claimed".equals(task.optString("status"))) return 0;

        // 先真发一条对话
        boolean ok = false;
        for (String m : CHAT_MODELS) {
            int code = chat(ctx, m);
            if (code == 200) {
                ok = true;
                break;
            }
        }
        if (!ok) return 0;

        // 再上报
        Object[] res = call(token, "/v1/ops/events", "POST", eventBody(task));
        if ((Integer) res[0] != 200) return 0;
        return ((JSONObject) res[1]).optInt("autoGrantedCredits", 0);
    }

    private static int claimAll(String token) {
        Object[] h = call(token, "/v1/ops/home", "GET", null);
        if ((Integer) h[0] != 200) return 0;
        JSONObject home = (JSONObject) h[1];
        int total = 0;

        JSONArray programs = home.optJSONArray("programs");
        if (programs == null) return 0;

        for (int i = 0; i < programs.length(); i++) {
            JSONObject p = programs.optJSONObject(i);
            if (p == null) continue;
            JSONArray tasks = p.optJSONArray("tasks");
            boolean claimable = false;
            if (tasks != null) {
                for (int k = 0; k < tasks.length(); k++) {
                    JSONObject t = tasks.optJSONObject(k);
                    if (t == null) continue;
                    String s = t.optString("status");
                    if ("completed".equals(s) || "claimable".equals(s)) {
                        claimable = true;
                        break;
                    }
                }
            }
            if (!claimable) continue;

            JSONObject body = new JSONObject();
            try { body.put("programKey", p.optString("key")); } catch (Exception ignored) {}

            for (String path : new String[]{"/v1/ops/claim", "/v1/ops/programs/claim"}) {
                Object[] r = call(token, path, "POST", body);
                int st = (Integer) r[0];
                if (st == 200) {
                    JSONObject o = (JSONObject) r[1];
                    total += o.optInt("creditsAwarded", o.optInt("credits", 0));
                    break;
                }
                if (st != 404) break;
            }
        }
        return total;
    }

    /** 通过本地网关发一条最小对话，触发首聊计数。 */
    private static int chat(Context ctx, String model) {
        int port = Prefs.port(ctx);
        try {
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("max_tokens", 24);
            JSONArray msgs = new JSONArray();
            JSONObject u = new JSONObject();
            u.put("role", "user");
            u.put("content", "hi");
            msgs.put(u);
            body.put("messages", msgs);

            HttpURLConnection c = (HttpURLConnection)
                    new URL("http://127.0.0.1:" + port + "/v1/chat/completions").openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(5000);
            c.setReadTimeout(120000);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Authorization", "Bearer any");
            OutputStream os = c.getOutputStream();
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            os.close();
            int code = c.getResponseCode();
            // 把响应读完，不然连接不复用
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                byte[] buf = new byte[4096];
                while (in.read(buf) > 0) { /* drain */ }
                in.close();
            }
            c.disconnect();
            return code;
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------------ 刷新 token

    private static String refresh(Context ctx, Creds c) {
        if (c.refreshToken == null || c.refreshToken.isEmpty()) return null;
        try {
            Map<String, String> form = new LinkedHashMap<>();
            form.put("grant_type", "refresh_token");
            form.put("client_id", CLIENT_ID);
            form.put("refresh_token", c.refreshToken);

            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : form.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8"))
                  .append('=')
                  .append(URLEncoder.encode(e.getValue(), "UTF-8"));
            }

            HttpURLConnection h = (HttpURLConnection) new URL(TOKEN_URL).openConnection();
            h.setRequestMethod("POST");
            h.setDoOutput(true);
            h.setConnectTimeout(15000);
            h.setReadTimeout(25000);
            h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            h.setRequestProperty("User-Agent", UA);
            OutputStream os = h.getOutputStream();
            os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            os.close();

            if (h.getResponseCode() != 200) {
                h.disconnect();
                return null;
            }
            String raw = readAll(h.getInputStream());
            h.disconnect();

            JSONObject o = new JSONObject(raw);
            String at = o.optString("access_token", "");
            if (at.isEmpty()) return null;

            Creds nc = new Creds(c.csk, c.devkey, c.deviceId, c.label);
            nc.accessToken = at;
            nc.refreshToken = o.optString("refresh_token", c.refreshToken);
            nc.expiresAt = System.currentTimeMillis() / 1000
                    + o.optInt("expires_in", 86400);
            Creds.save(ctx, nc);
            Lg.i("刷新了 access_token");
            return at;
        } catch (Exception e) {
            Lg.w("刷新 token 失败: " + e);
            return null;
        }
    }

    // ------------------------------------------------------------ HTTP

    private static Object[] call(String token, String path, String method, JSONObject body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(CREDITS + path).openConnection();
            c.setRequestMethod(method);
            if (body != null) c.setDoOutput(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(40000);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", UA);
            if (body != null) {
                c.setRequestProperty("Content-Type", "application/json");
                OutputStream os = c.getOutputStream();
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                os.close();
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String raw = readAll(in);
            JSONObject o;
            try {
                o = new JSONObject(raw);
            } catch (Exception e) {
                o = new JSONObject();
            }
            return new Object[]{code, o};
        } catch (Exception e) {
            return new Object[]{0, new JSONObject()};
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String readAll(InputStream in) {
        if (in == null) return "";
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------ 工具

    private static JSONObject findTask(JSONObject home, String programKey) {
        JSONArray ps = home.optJSONArray("programs");
        if (ps == null) return null;
        for (int i = 0; i < ps.length(); i++) {
            JSONObject p = ps.optJSONObject(i);
            if (p == null || !programKey.equals(p.optString("key"))) continue;
            JSONArray ts = p.optJSONArray("tasks");
            if (ts != null && ts.length() > 0) return ts.optJSONObject(0);
        }
        return null;
    }

    private static JSONObject eventBody(JSONObject task) {
        JSONObject b = new JSONObject();
        try {
            String ek = task.optString("eventKey");
            String pk = task.optString("periodKey");
            b.put("eventId", ek + "-" + pk);
            b.put("eventKey", ek);
            b.put("periodKey", pk);
            b.put("count", 1);
        } catch (Exception ignored) {}
        return b;
    }
}

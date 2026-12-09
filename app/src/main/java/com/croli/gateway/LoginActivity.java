package com.croli.gateway;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 登录 + 一键注册。
 *
 * 流程：
 *   WebView 打开 Clerk 授权页 → 用户登录 → 页面跳到 127.0.0.1:53535/callback
 *   → WebView 拦下这个 URL（不真的去连）→ 拿 code 换 token → 领 csk → 注册设备
 *
 * 全程不需要电脑、不需要二维码、不需要复制粘贴。
 */
public class LoginActivity extends Activity {

    private static final String CLIENT_ID = "znV4SkcUsY1AektQ";
    private static final String ISSUER = "https://clerk.croli.net";
    private static final String TOKEN_URL = ISSUER + "/oauth/token";
    private static final String CB_PORT = "53535";
    private static final String REDIRECT = "http://127.0.0.1:" + CB_PORT + "/callback";
    private static final String SK_URL = "https://api.croli.net/relay/api/deepseek/sk";

    private WebView web;
    private TextView tip;
    private ProgressBar bar;

    private String verifier;
    private String state;
    private boolean busy;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(buildUi());
        start();
    }

    private android.view.View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF101114);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(14), dp(16), dp(10));

        tip = new TextView(this);
        tip.setText("正在打开登录页…");
        tip.setTextSize(14);
        tip.setTextColor(0xFFEDEFF3);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        head.addView(tip, tp);

        bar = new ProgressBar(this);
        bar.setIndeterminate(true);
        bar.setVisibility(android.view.View.GONE);
        head.addView(bar, new LinearLayout.LayoutParams(dp(22), dp(22)));

        root.addView(head);

        web = new WebView(this);
        web.setBackgroundColor(Color.WHITE);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString(s.getUserAgentString());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return handleUrl(req.getUrl().toString());
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return handleUrl(url);
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }

    // ------------------------------------------------------------ 登录

    private void start() {
        verifier = b64u(randomBytes(48));
        String challenge = b64u(sha256(verifier.getBytes(StandardCharsets.UTF_8)));
        state = b64u(randomBytes(16));

        String url = ISSUER + "/oauth/authorize?"
                + "response_type=code"
                + "&client_id=" + CLIENT_ID
                + "&redirect_uri=" + enc(REDIRECT)
                + "&scope=" + enc("profile email offline_access")
                + "&code_challenge=" + challenge
                + "&code_challenge_method=S256"
                + "&state=" + state;

        Lg.i("打开登录页");
        web.loadUrl(url);
        tip.setText("请在上方登录 Croli 账号");
    }

    /** 拦到回调就吃掉，不真的去连 127.0.0.1。 */
    private boolean handleUrl(String url) {
        if (url == null) return false;
        if (!url.startsWith("http://127.0.0.1:" + CB_PORT + "/callback")) {
            return false;
        }
        if (busy) return true;
        busy = true;

        Map<String, String> q = parseQuery(url);
        String code = q.get("code");
        String err = q.get("error");
        String desc = q.get("error_description");
        String gotState = q.get("state");

        if (code == null) {
            fail("登录未完成：" + (err != null ? err + " " + nvl(desc) : "没有拿到 code"));
            return true;
        }
        if (gotState != null && !gotState.equals(state)) {
            Lg.w("state 不匹配，仍继续");
        }

        tip.setText("登录成功，正在换取凭据…");
        bar.setVisibility(android.view.View.VISIBLE);
        web.setVisibility(android.view.View.GONE);

        new Thread(() -> finishLogin(code)).start();
        return true;
    }

    private void finishLogin(String code) {
        try {
            // 1) code -> access_token
            Map<String, String> form = new LinkedHashMap<>();
            form.put("grant_type", "authorization_code");
            form.put("client_id", CLIENT_ID);
            form.put("redirect_uri", REDIRECT);
            form.put("code", code);
            form.put("code_verifier", verifier);

            String tokRaw = postForm(TOKEN_URL, form);
            JSONObject tokJson = new JSONObject(tokRaw);
            String access = tokJson.optString("access_token", "");
            if (access.isEmpty()) {
                fail("换 token 失败：" + trim(tokRaw, 200));
                return;
            }
            String refresh = tokJson.optString("refresh_token", "");
            Lg.i("拿到 access_token");

            // 2) 领 csk
            String csk = "";
            try {
                String skRaw = postJson(SK_URL, "{}", access);
                JSONObject sk = new JSONObject(skRaw);
                csk = sk.optString("sk",
                        sk.optString("apiKey", sk.optString("key", "")));
            } catch (Exception e) {
                Lg.w("领 csk 出错: " + e);
            }
            if (csk.isEmpty()) {
                fail("登录成功但没领到 csk");
                return;
            }
            Lg.i("领到 csk " + csk.substring(0, Math.min(14, csk.length())) + "…");

            // 3) 注册设备
            ui(() -> tip.setText("正在注册设备…"));
            Registrar.Result r = Registrar.register(
                    access, null,
                    android.os.Build.MODEL == null ? "android" : android.os.Build.MODEL);

            if (!r.ok) {
                String hint = "";
                if ("account_device_limit".equals(r.error)) {
                    hint = "\n\n这个账号的设备名额已满。\n"
                            + "去 croli.net 的「我的设备」里删掉不用的，再试一次。";
                }
                fail("设备注册失败：" + r.error + hint);
                return;
            }

            Creds nc = new Creds(csk, r.pkcs8, r.deviceId,
                    "signed-in");
            // 签到/积分用的是 access_token，跟 csk 是两套凭据，必须一起存下来
            nc.accessToken = access;
            nc.refreshToken = refresh;
            nc.expiresAt = System.currentTimeMillis() / 1000
                    + tokJson.optInt("expires_in", 86400);
            Creds.save(this, nc);
            Lg.i("注册完成 device=" + r.deviceId.substring(0, 12)
                    + "，已保存 access_token");

            ui(() -> {
                bar.setVisibility(android.view.View.GONE);
                tip.setText("✅ 搞定，网关可以用最新凭据了");
                setResult(RESULT_OK, new Intent());
                MainActivity.pendingRestart = true;
                // 弹一次，让用户能把 token 抄走（签到、别的设备都用得上）
                new android.app.AlertDialog.Builder(LoginActivity.this)
                        .setTitle("登录成功")
                        .setMessage("设备已注册，签到功能可以用了。\n\n"
                                + "access_token（其它设备要用就复制这个）：\n\n"
                                + access)
                        .setPositiveButton("复制 token", (d, w) -> {
                            android.content.ClipboardManager cm =
                                    (android.content.ClipboardManager)
                                            getSystemService(CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(android.content.ClipData
                                        .newPlainText("access_token", access));
                                android.widget.Toast.makeText(this, "已复制",
                                        android.widget.Toast.LENGTH_SHORT).show();
                            }
                            finish();
                        })
                        .setNegativeButton("关闭", (d, w) -> finish())
                        .setCancelable(false)
                        .show();
            });
        } catch (Exception e) {
            fail("出错：" + e);
        }
    }

    private void fail(String msg) {
        Lg.w(msg);
        ui(() -> {
            bar.setVisibility(android.view.View.GONE);
            tip.setText(msg);
            new android.app.AlertDialog.Builder(this)
                    .setTitle("没能完成")
                    .setMessage(msg)
                    .setPositiveButton("重试", (d, w) -> {
                        busy = false;
                        web.setVisibility(android.view.View.VISIBLE);
                        start();
                    })
                    .setNegativeButton("退出", (d, w) -> finish())
                    .show();
        });
    }

    // ------------------------------------------------------------ 网络

    private static String postForm(String url, Map<String, String> form) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return doPost(url, sb.toString().getBytes(StandardCharsets.UTF_8),
                "application/x-www-form-urlencoded", null);
    }

    private static String postJson(String url, String json, String token) throws Exception {
        return doPost(url, json.getBytes(StandardCharsets.UTF_8),
                "application/json", token);
    }

    private static String doPost(String url, byte[] body, String ctype, String token)
            throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(20000);
        c.setReadTimeout(40000);
        c.setRequestProperty("Content-Type", ctype);
        c.setRequestProperty("Accept", "application/json");
        if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
        OutputStream os = c.getOutputStream();
        os.write(body);
        os.close();

        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        }
        c.disconnect();
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------ 工具

    private static Map<String, String> parseQuery(String url) {
        Map<String, String> out = new LinkedHashMap<>();
        int q = url.indexOf('?');
        if (q < 0) return out;
        String s = url.substring(q + 1);
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        for (String kv : s.split("&")) {
            int e = kv.indexOf('=');
            if (e < 0) continue;
            try {
                out.put(URLDecoder.decode(kv.substring(0, e), "UTF-8"),
                        URLDecoder.decode(kv.substring(e + 1), "UTF-8"));
            } catch (Exception ignored) {}
        }
        return out;
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        new SecureRandom().nextBytes(b);
        return b;
    }

    private static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String b64u(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String nvl(String s) { return s == null ? "" : s; }

    private static String trim(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }

    private void ui(Runnable r) { runOnUiThread(r); }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}

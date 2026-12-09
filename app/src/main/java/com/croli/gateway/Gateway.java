package com.croli.gateway;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 本地 OpenAI 兼容网关。一个线程收连接，每个连接一个线程处理。
 *
 * 路由：
 *   GET  /v1/models
 *   POST /v1/chat/completions   （支持 stream）
 *   GET  /__status
 */
public final class Gateway {

    public static final int DEFAULT_PORT = 18901;
    private static final String UPSTREAM = "https://ds.croli.net";
    private static final String[] MODELS = {
            "claude-opus-5.5", "gpt-6.1-sol", "gpt-5.6-luna", "DeepSeek-V4.1-Flash"
    };
    private static final int TIMEOUT_MS = 600_000;

    private final CroliSigner signer;
    private final int port;
    private ServerSocket server;
    private volatile boolean running;
    private volatile long lastOk, lastFail;
    private volatile String lastError = "";
    private volatile int okCount, failCount;

    public Gateway(CroliSigner signer, int port) {
        this.signer = signer;
        this.port = port;
    }

    public void start() throws Exception {
        server = new ServerSocket(port, 50, java.net.InetAddress.getByName("0.0.0.0"));
        running = true;
        Thread t = new Thread(() -> {
            while (running) {
                try {
                    Socket s = server.accept();
                    Thread h = new Thread(() -> handle(s));
                    h.setDaemon(true);
                    h.start();
                } catch (Exception e) {
                    if (running) Lg.w("accept: " + e);
                }
            }
        }, "gateway-accept");
        t.setDaemon(true);
        t.start();
        Lg.i("网关已启动 0.0.0.0:" + port + "  device=" + signer.deviceId().substring(0, 12));
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
    }

    public int port() { return port; }

    public String statusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("port", port);
            o.put("device", signer.deviceId());
            o.put("upstream", UPSTREAM);
            o.put("ok", okCount);
            o.put("fail", failCount);
            o.put("last_error", lastError);
            JSONArray arr = new JSONArray();
            for (String m : MODELS) arr.put(m);
            o.put("models", arr);
        } catch (Exception ignored) {}
        return o.toString();
    }

    // ------------------------------------------------------------ 连接处理

    private void handle(Socket sock) {
        try {
            sock.setSoTimeout(TIMEOUT_MS);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();

            String reqLine = readLine(in);
            if (reqLine == null || reqLine.isEmpty()) { sock.close(); return; }
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) { sock.close(); return; }
            String method = parts[0], target = parts[1];

            int contentLength = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase("Content-Length")) {
                    try { contentLength = Integer.parseInt(line.substring(c + 1).trim()); }
                    catch (NumberFormatException ignored) {}
                }
            }
            byte[] body = new byte[0];
            if (contentLength > 0) {
                body = new byte[contentLength];
                int off = 0;
                while (off < contentLength) {
                    int n = in.read(body, off, contentLength - off);
                    if (n < 0) break;
                    off += n;
                }
            }

            String path = target.split("\\?")[0];

            if (method.equals("GET") && path.startsWith("/v1/models")) {
                writeJson(out, 200, modelsJson());
            } else if (method.equals("GET") && path.startsWith("/__status")) {
                writeJson(out, 200, statusJson());
            } else if (method.equals("POST") && path.startsWith("/v1/chat/completions")) {
                handleChat(out, body);
            } else {
                writeJson(out, 404, "{\"error\":{\"message\":\"not found\"}}");
            }
            out.flush();
            sock.close();
        } catch (Exception e) {
            Lg.w("handle: " + e);
            try { sock.close(); } catch (Exception ignored) {}
        }
    }

    private String modelsJson() {
        try {
            JSONArray data = new JSONArray();
            for (String m : MODELS) {
                JSONObject o = new JSONObject();
                o.put("id", m);
                o.put("object", "model");
                o.put("created", 0);
                o.put("owned_by", "croli");
                data.put(o);
            }
            JSONObject root = new JSONObject();
            root.put("object", "list");
            root.put("data", data);
            return root.toString();
        } catch (Exception e) {
            return "{\"object\":\"list\",\"data\":[]}";
        }
    }

    // ------------------------------------------------------------ 对话

    private void handleChat(OutputStream out, byte[] body) throws Exception {
        JSONObject req;
        try {
            req = new JSONObject(new String(body, StandardCharsets.UTF_8));
        } catch (Exception e) {
            writeJson(out, 400, "{\"error\":{\"message\":\"bad json\"}}");
            return;
        }
        String model = req.optString("model", "claude-opus-5.5");
        boolean stream = req.optBoolean("stream", false);

        JSONObject areq = toAnthropic(req);
        byte[] payload = areq.toString().getBytes(StandardCharsets.UTF_8);

        HttpURLConnection conn = open("/v1/messages", payload);
        int code = conn.getResponseCode();

        if (code != 200) {
            failCount++;
            String err = readAll(conn.getErrorStream());
            lastError = "HTTP " + code + ": " + trim(err, 200);
            Lg.w("上游 " + code + ": " + trim(err, 300));
            writeRaw(out, code, err.isEmpty()
                    ? "{\"error\":{\"message\":\"upstream " + code + "\"}}"
                    : err, "application/json");
            conn.disconnect();
            return;
        }
        okCount++;
        lastOk = System.currentTimeMillis();

        if (!stream) {
            String raw = readAll(conn.getInputStream());
            conn.disconnect();
            try {
                writeJson(out, 200, toOpenAi(new JSONObject(raw), model));
            } catch (Exception e) {
                writeJson(out, 502, "{\"error\":{\"message\":\"parse upstream failed\"}}");
            }
            return;
        }

        // 流式：Anthropic SSE -> OpenAI SSE
        OutputStream os = out;
        os.write(("HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/event-stream; charset=utf-8\r\n"
                + "Cache-Control: no-cache\r\n"
                + "Connection: close\r\n"
                + "\r\n").getBytes(StandardCharsets.UTF_8));
        os.flush();

        writeSse(os, sseChunk(model, "", null));
        InputStream es = conn.getInputStream();
        String line;
        String pending = "";
        java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(es, StandardCharsets.UTF_8));
        while ((line = br.readLine()) != null) {
            line = line.trim();
            if (!line.startsWith("data:")) continue;
            String p = line.substring(5).trim();
            if (p.equals("[DONE]")) break;
            try {
                JSONObject ev = new JSONObject(p);
                String type = ev.optString("type");
                if ("content_block_delta".equals(type)) {
                    JSONObject d = ev.optJSONObject("delta");
                    if (d != null && "text_delta".equals(d.optString("type"))) {
                        String txt = d.optString("text", "");
                        if (!txt.isEmpty()) writeSse(os, sseChunk(model, txt, null));
                    }
                } else if ("message_delta".equals(type)) {
                    JSONObject d = ev.optJSONObject("delta");
                    String sr = d == null ? null : d.optString("stop_reason", null);
                    String fin = "end_turn".equals(sr) || sr == null ? "stop"
                            : "max_tokens".equals(sr) ? "length" : "stop";
                    writeSse(os, sseChunk(model, "", fin));
                }
            } catch (Exception ignored) {}
        }
        writeSse(os, "data: [DONE]\n\n");
        os.flush();
        conn.disconnect();
    }

    private static void writeSse(OutputStream os, String s) throws Exception {
        os.write(s.getBytes(StandardCharsets.UTF_8));
        os.flush();
    }

    private String sseChunk(String model, String delta, String finish) {
        try {
            JSONObject o = new JSONObject();
            o.put("id", "chatcmpl-croli");
            o.put("object", "chat.completion.chunk");
            o.put("created", System.currentTimeMillis() / 1000);
            o.put("model", model);
            JSONObject ch = new JSONObject();
            ch.put("index", 0);
            JSONObject d = new JSONObject();
            if (delta != null && !delta.isEmpty()) d.put("content", delta);
            ch.put("delta", d);
            ch.put("finish_reason", finish == null ? JSONObject.NULL : finish);
            JSONArray arr = new JSONArray();
            arr.put(ch);
            o.put("choices", arr);
            return "data: " + o + "\n\n";
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------ 协议转换

    /** OpenAI chat.completions -> Anthropic messages。 */
    private static JSONObject toAnthropic(JSONObject body) throws Exception {
        JSONArray msgs = body.optJSONArray("messages");
        List<String> system = new ArrayList<>();
        JSONArray out = new JSONArray();

        if (msgs != null) {
            for (int i = 0; i < msgs.length(); i++) {
                JSONObject m = msgs.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role");
                Object content = m.opt("content");
                if ("system".equals(role)) {
                    if (content instanceof String) system.add((String) content);
                    continue;
                }
                JSONObject nm = new JSONObject();
                nm.put("role", "assistant".equals(role) ? "assistant" : "user");
                nm.put("content", content instanceof String ? content : String.valueOf(content));
                out.put(nm);
            }
        }

        JSONObject req = new JSONObject();
        req.put("model", body.optString("model", "claude-opus-5.5"));
        int mt = body.optInt("max_tokens", 0);
        if (mt <= 0) mt = body.optInt("max_completion_tokens", 4096);
        req.put("max_tokens", mt > 0 ? mt : 4096);
        req.put("messages", out);
        if (!system.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (String s : system) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(s);
            }
            req.put("system", sb.toString());
        }
        if (body.has("temperature") && !body.isNull("temperature"))
            req.put("temperature", body.optDouble("temperature"));
        if (body.has("top_p") && !body.isNull("top_p"))
            req.put("top_p", body.optDouble("top_p"));
        if (body.optBoolean("stream", false)) req.put("stream", true);
        return req;
    }

    /** Anthropic messages -> OpenAI chat.completion。 */
    private static String toOpenAi(JSONObject d, String model) throws Exception {
        StringBuilder text = new StringBuilder();
        JSONArray content = d.optJSONArray("content");
        if (content != null) {
            for (int i = 0; i < content.length(); i++) {
                JSONObject p = content.optJSONObject(i);
                if (p != null && "text".equals(p.optString("type")))
                    text.append(p.optString("text", ""));
            }
        }
        JSONObject usage = d.optJSONObject("usage");
        int in = usage == null ? 0 : usage.optInt("input_tokens", 0);
        int outTok = usage == null ? 0 : usage.optInt("output_tokens", 0);

        String fin = d.optString("stop_reason", "end_turn");
        String fr = "max_tokens".equals(fin) ? "length"
                : "refusal".equals(fin) ? "content_filter" : "stop";

        JSONObject msg = new JSONObject();
        msg.put("role", "assistant");
        msg.put("content", text.toString());

        JSONObject choice = new JSONObject();
        choice.put("index", 0);
        choice.put("message", msg);
        choice.put("finish_reason", fr);

        JSONArray choices = new JSONArray();
        choices.put(choice);

        JSONObject u = new JSONObject();
        u.put("prompt_tokens", in);
        u.put("completion_tokens", outTok);
        u.put("total_tokens", in + outTok);

        JSONObject root = new JSONObject();
        root.put("id", d.optString("id", "chatcmpl-croli"));
        root.put("object", "chat.completion");
        root.put("created", System.currentTimeMillis() / 1000);
        root.put("model", model);
        root.put("choices", choices);
        root.put("usage", u);
        return root.toString();
    }

    // ------------------------------------------------------------ 上游

    private HttpURLConnection open(String path, byte[] payload) throws Exception {
        String[] sig = signer.sign("POST", path, payload);
        URL u = new URL(UPSTREAM + path);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(30_000);
        c.setReadTimeout(TIMEOUT_MS);
        c.setRequestProperty("Authorization", "Bearer " + signer.csk());
        c.setRequestProperty("x-app", "cli");
        c.setRequestProperty("User-Agent", CroliSigner.CLI_UA);
        c.setRequestProperty("anthropic-version", "2023-06-01");
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("x-croli-device-id", signer.deviceId());
        c.setRequestProperty("x-croli-timestamp", sig[0]);
        c.setRequestProperty("x-croli-nonce", sig[1]);
        c.setRequestProperty("x-croli-signature", sig[2]);
        OutputStream os = c.getOutputStream();
        os.write(payload);
        os.flush();
        os.close();
        return c;
    }

    // ------------------------------------------------------------ IO 工具

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) break;
        }
        if (c < 0 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String readAll(InputStream in) {
        if (in == null) return "";
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeJson(OutputStream out, int code, String json) throws Exception {
        writeRaw(out, code, json, "application/json; charset=utf-8");
    }

    private static void writeRaw(OutputStream out, int code, String body, String ctype)
            throws Exception {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " " + reason(code) + "\r\n"
                + "Content-Type: " + ctype + "\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(b);
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 429: return "Too Many Requests";
            case 502: return "Bad Gateway";
            case 503: return "Service Unavailable";
            default: return "OK";
        }
    }

    private static String trim(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }
}

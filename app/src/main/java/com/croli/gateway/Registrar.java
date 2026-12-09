package com.croli.gateway;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/**
 * 纯软件注册 Croli 设备。
 *
 * 待签串（2026-12-10 逆向确认）：
 *     croli-device-register\n<challenge>\n<machineHash>
 *
 * 请求体：
 *     {deviceId, publicKey, challenge, signature,
 *      keyStorage, machineHash, deviceName}
 *
 * 服务端只验 signature，keyStorage / machineHash 内容不校验。
 */
public final class Registrar {

    private static final String API = "https://api.croli.net";
    private static final String PREFIX = "croli-device-register";
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 17; 25102RK69C) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/157.0.0.0 Mobile Safari/537.36";

    /** 注册结果。 */
    public static final class Result {
        public final boolean ok;
        public final String deviceId;
        public final String publicKey;
        public final String pkcs8;      // base64 DER
        public final String error;

        Result(boolean ok, String did, String pub, String key, String err) {
            this.ok = ok;
            this.deviceId = did;
            this.publicKey = pub;
            this.pkcs8 = key;
            this.error = err;
        }
    }

    /** 用 access_token 领该账号的 csk_（幂等，多次调用返回同一个）。 */
    public static String fetchCsk(String accessToken) {
        try {
            String raw = postRaw("/relay/api/deepseek/sk", new JSONObject(), accessToken);
            JSONObject o = new JSONObject(raw);
            return o.optString("sk", o.optString("apiKey", o.optString("key", "")));
        } catch (Exception e) {
            return "";
        }
    }

    /** 注册新设备。existingPkcs8 传 null 表示生成新的。 */
    public static Result register(String accessToken, String existingPkcs8, String deviceName)
            throws Exception {

        PrivateKey priv;
        byte[] pkcs8Der;
        if (existingPkcs8 != null && !existingPkcs8.isEmpty()) {
            pkcs8Der = Base64.getDecoder().decode(existingPkcs8);
            priv = KeyFactory.getInstance("EC")
                    .generatePrivate(new PKCS8EncodedKeySpec(pkcs8Der));
        } else {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
            KeyPair kp = g.generateKeyPair();
            priv = kp.getPrivate();
            pkcs8Der = priv.getEncoded();
        }

        // 公钥点：从 PKCS8 尾部抠 65 字节
        byte[] point = extractPoint(pkcs8Der);
        String deviceId = CroliSigner.sha256Hex(point);
        String pubB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(point);

        // 1) challenge
        JSONObject chResp = post("/relay/api/device/challenge", new JSONObject(), accessToken);
        if (chResp == null || !chResp.has("challenge")) {
            return new Result(false, deviceId, pubB64,
                    Base64.getEncoder().encodeToString(pkcs8Der),
                    "拿不到 challenge");
        }
        String challenge = chResp.getString("challenge");

        // 2) machineHash（服务端不校验内容）
        String machineHash = CroliSigner.sha256Hex(
                ("croli-device-" + deviceId).getBytes(StandardCharsets.UTF_8));

        // 3) 签名
        String msg = PREFIX + "\n" + challenge + "\n" + machineHash;
        Signature sg = Signature.getInstance("SHA256withECDSA");
        sg.initSign(priv);
        sg.update(msg.getBytes(StandardCharsets.UTF_8));
        String sig = Base64.getUrlEncoder().withoutPadding().encodeToString(sg.sign());

        // 4) 注册
        JSONObject body = new JSONObject();
        body.put("deviceId", deviceId);
        body.put("publicKey", pubB64);
        body.put("challenge", challenge);
        body.put("signature", sig);
        body.put("keyStorage", "keychain");
        body.put("machineHash", machineHash);
        body.put("deviceName", deviceName == null || deviceName.isEmpty()
                ? "android" : deviceName);

        String raw = postRaw("/relay/api/device/register", body, accessToken);
        JSONObject resp = null;
        try { resp = new JSONObject(raw); } catch (Exception ignored) {}

        boolean ok = resp != null && resp.optBoolean("success", false);
        String err = "";
        if (!ok) {
            err = resp != null ? resp.optString("error",
                    resp.optString("message", "注册失败")) : "注册失败";
        }
        return new Result(ok, deviceId, pubB64,
                Base64.getEncoder().encodeToString(pkcs8Der), err);
    }

    /** PKCS8 尾部的 65 字节未压缩公钥点。 */
    private static byte[] extractPoint(byte[] pkcs8) {
        for (int i = pkcs8.length - 65; i >= 0; i--) {
            if (pkcs8[i] == 0x04) {
                byte[] out = new byte[65];
                System.arraycopy(pkcs8, i, out, 0, 65);
                return out;
            }
        }
        throw new IllegalStateException("PKCS8 里找不到公钥点");
    }

    // ------------------------------------------------------------ HTTP

    private static JSONObject post(String path, JSONObject body, String token) {
        try {
            return new JSONObject(postRaw(path, body, token));
        } catch (Exception e) {
            return null;
        }
    }

    private static String postRaw(String path, JSONObject body, String token) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(API + path).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", UA);
            OutputStream os = c.getOutputStream();
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            os.close();

            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            return readAll(is);
        } catch (Exception e) {
            return "{\"error\":\"" + e.toString().replace("\"", "'") + "\"}";
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "{}";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }
}

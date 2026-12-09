package com.croli.gateway;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/**
 * Croli 上游签名。
 *
 * 签名串是 6 行，\n 连接、末尾不加换行：
 *     METHOD
 *     pathname            （只含 pathname，不含 query）
 *     timestamp           （Unix 秒）
 *     nonce               （16 字节 hex）
 *     sha256(body) hex
 *     sha256(csk_) hex
 *
 * 签名 = base64url(DER(ECDSA-P256/SHA-256))。
 * device_id = sha256(0x04 || X || Y) 的 hex，预先算好传进来。
 */
public final class CroliSigner {

    public static final String CLI_UA =
            "claude-cli/2.1.300 (external, sdk-ts, agent-sdk/0.3.300)";

    private final PrivateKey key;
    private final String csk;
    private final String deviceId;

    public CroliSigner(String csk, String devkeyB64, String deviceId) throws Exception {
        this.csk = csk;
        this.deviceId = deviceId;
        byte[] der = Base64.getDecoder().decode(devkeyB64.trim());
        KeyFactory kf = KeyFactory.getInstance("EC");
        this.key = kf.generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    public String deviceId() {
        return deviceId;
    }

    public String csk() {
        return csk;
    }

    /** 返回 {timestamp, nonce, signature}。path 只传 pathname。 */
    public String[] sign(String method, String path, byte[] body) throws Exception {
        String ts = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = hex(randomBytes(16));
        String msg = method.toUpperCase() + "\n"
                + path + "\n"
                + ts + "\n"
                + nonce + "\n"
                + sha256Hex(body == null ? new byte[0] : body) + "\n"
                + sha256Hex(csk.getBytes(StandardCharsets.UTF_8));

        Signature sg = Signature.getInstance("SHA256withECDSA");
        sg.initSign(key);
        sg.update(msg.getBytes(StandardCharsets.UTF_8));
        String sig = Base64.getUrlEncoder().withoutPadding().encodeToString(sg.sign());

        return new String[]{ts, nonce, sig};
    }

    public static String sha256Hex(byte[] b) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xF, 16));
            sb.append(Character.forDigit(x & 0xF, 16));
        }
        return sb.toString();
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        new java.security.SecureRandom().nextBytes(b);
        return b;
    }
}

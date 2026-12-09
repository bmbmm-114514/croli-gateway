package com.croli.gateway;

import android.content.Context;
import android.content.SharedPreferences;

/** 账号凭据：csk + 设备私钥 + deviceId（+ 签到用的 access_token）。 */
public final class Creds {

    private static final String PREF = "croli";
    private static final String K_CSK = "csk";
    private static final String K_KEY = "devkey";
    private static final String K_DEV = "device";
    private static final String K_LABEL = "label";
    private static final String K_AT = "access_token";
    private static final String K_RT = "refresh_token";
    private static final String K_EXP = "expires_at";

    public final String csk;
    public final String devkey;
    public final String deviceId;
    public final String label;

    public String accessToken = "";
    public String refreshToken = "";
    public long expiresAt = 0;

    public Creds(String csk, String devkey, String deviceId, String label) {
        this.csk = csk == null ? "" : csk;
        this.devkey = devkey == null ? "" : devkey;
        this.deviceId = deviceId == null ? "" : deviceId;
        this.label = label == null ? "" : label;
    }

    public boolean valid() {
        return !csk.isEmpty() && !devkey.isEmpty()
                && deviceId != null && deviceId.length() == 64;
    }

    public boolean canCheckIn() {
        return !accessToken.isEmpty();
    }

    public static Creds load(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String csk = p.getString(K_CSK, "");
        String key = p.getString(K_KEY, "");
        String dev = p.getString(K_DEV, "");
        String label = p.getString(K_LABEL, "");
        if (csk == null || csk.isEmpty()) {
            csk = Bundled.CSK;
            key = Bundled.DEVKEY;
            dev = Bundled.DEVICE_ID;
            label = Bundled.LABEL;
            p.edit()
                    .putString(K_CSK, csk).putString(K_KEY, key)
                    .putString(K_DEV, dev).putString(K_LABEL, label)
                    .apply();
        }
        Creds c = new Creds(csk, key, dev, label);
        c.accessToken = nz(p.getString(K_AT, ""));
        c.refreshToken = nz(p.getString(K_RT, ""));
        c.expiresAt = p.getLong(K_EXP, 0);
        return c;
    }

    public static void save(Context ctx, Creds c) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(K_CSK, c.csk).putString(K_KEY, c.devkey)
                .putString(K_DEV, c.deviceId).putString(K_LABEL, c.label)
                .putString(K_AT, c.accessToken).putString(K_RT, c.refreshToken)
                .putLong(K_EXP, c.expiresAt)
                .apply();
    }

    public static void clear(Context ctx) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().apply();
    }

    private static String nz(String s) { return s == null ? "" : s; }
}

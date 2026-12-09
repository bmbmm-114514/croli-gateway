package com.croli.gateway;

import android.content.Context;
import android.content.SharedPreferences;

/** 简单设置。 */
public final class Prefs {

    private static final String P = "croli-prefs";
    private static final String K_PORT = "port";
    private static final String K_LAST_CHECKIN = "last_checkin";
    private static final String K_AUTO_CHECKIN = "auto_checkin";

    public static int port(Context ctx) {
        return ctx.getSharedPreferences(P, Context.MODE_PRIVATE)
                .getInt(K_PORT, Gateway.DEFAULT_PORT);
    }

    public static void setPort(Context ctx, int port) {
        ctx.getSharedPreferences(P, Context.MODE_PRIVATE).edit()
                .putInt(K_PORT, port).apply();
    }

    public static String lastCheckin(Context ctx) {
        return ctx.getSharedPreferences(P, Context.MODE_PRIVATE)
                .getString(K_LAST_CHECKIN, "");
    }

    public static void setLastCheckin(Context ctx, String day) {
        ctx.getSharedPreferences(P, Context.MODE_PRIVATE).edit()
                .putString(K_LAST_CHECKIN, day).apply();
    }

    public static boolean autoCheckin(Context ctx) {
        return ctx.getSharedPreferences(P, Context.MODE_PRIVATE)
                .getBoolean(K_AUTO_CHECKIN, true);
    }

    public static void setAutoCheckin(Context ctx, boolean on) {
        ctx.getSharedPreferences(P, Context.MODE_PRIVATE).edit()
                .putBoolean(K_AUTO_CHECKIN, on).apply();
    }
}

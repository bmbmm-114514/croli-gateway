package com.croli.gateway;

/**
 * 构建期注入的凭据。
 *
 * 默认全空 —— 用户装好后点「登录并注册」自己填。
 * 想预置凭据的话，在 app/build.gradle.kts 里用 buildConfigField
 * 或者直接改这个文件（记得别提交）。
 */
public final class Bundled {
    public static final String CSK = "";
    public static final String DEVKEY = "";
    public static final String DEVICE_ID = "";
    public static final String LABEL = "";
}

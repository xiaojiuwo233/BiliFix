package com.xjw.bilifix.in.core;

import static com.xjw.bilifix.in.core.ModuleConstants.TARGET_PACKAGE;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

/** The host's version. The 6.x hosts have different code, so they only get a notice. */
public final class HostVersion {
    private static final String MODERN_CLASS =
            "tv.danmaku.bili.khomeapi.service.HomeTabServiceKt";

    private final String versionName;
    private final long versionCode;
    private final boolean incompatible;

    private HostVersion(String versionName, long versionCode, boolean incompatible) {
        this.versionName = versionName;
        this.versionCode = versionCode;
        this.incompatible = incompatible;
    }

    public static HostVersion detect(ClassLoader classLoader) {
        PackageInfo info = packageInfo();
        if (info == null) {
            boolean modern = isModernClassPresent(classLoader);
            return new HostVersion(modern ? "6.x" : "unknown", -1L, modern);
        }
        long code = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? info.getLongVersionCode() : info.versionCode;
        // Repackaged hosts can lose the name; 6.2.6 has the code 9060400.
        return new HostVersion(info.versionName, code, info.versionName == null
                ? code >= 9_060_400L : info.versionName.startsWith("6."));
    }

    public boolean isIncompatible() {
        return incompatible;
    }

    /** Negative when it could not be read. */
    public long versionCode() {
        return versionCode;
    }

    public String versionName() {
        return versionName;
    }

    @Override
    public String toString() {
        return versionName + " (" + versionCode + (incompatible ? "), incompatible" : ")");
    }

    private static PackageInfo packageInfo() {
        try {
            // The Application does not exist yet.
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
            Context context = (Context) activityThread.getMethod("getSystemContext").invoke(thread);
            return context.getPackageManager().getPackageInfo(TARGET_PACKAGE, 0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isModernClassPresent(ClassLoader classLoader) {
        try {
            Class.forName(MODERN_CLASS, false, classLoader);
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }
}

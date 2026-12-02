package com.xjw.bilifix.in.feature.emoticon;

import android.content.Context;
import android.net.Uri;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.HostApplication;
import com.xjw.bilifix.in.core.RestHookHub;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;

/** Restores paid emoticon packages hidden by the international app's obsolete request identity. */
public final class PaidEmoticonHooks {
    private static final String API_HOST = "api.bilibili.com";
    private static final String EMOTICON_PATH_PREFIX = "/x/emote/";
    private static final String MOBI_APP = "android";
    private static final int BUILD = 9060300;
    private static final String VERSION_NAME = "9.6.0";
    private static final String CHANNEL = "master";
    private static final String STATISTICS =
            "{\"appId\":14,\"platform\":3,\"version\":\"9.6.0\",\"abtest\":\"\"}";

    private final HookApi module;
    private final ClassLoader classLoader;
    private final RestHookHub restHub;
    private final ThreadLocal<String> requestScope = new ThreadLocal<>();
    private final AtomicInteger requestLogCount = new AtomicInteger();
    private final AtomicInteger parameterLogCount = new AtomicInteger();
    public PaidEmoticonHooks(HookApi module, ClassLoader classLoader, RestHookHub restHub) {
        this.module = module;
        this.classLoader = classLoader;
        this.restHub = restHub;
    }

    public void install() {
        module.installGroup("paid emoticon REST identity", this::installRestIdentityHooks);
    }

    private void installRestIdentityHooks() throws Throwable {
        Class<?> libBiliClass = module.load(classLoader,
                "com.bilibili.nativelibrary.LibBili");
        Method domesticAppKey = module.declaredMethod(libBiliClass, "f", String.class);

        restHub.addRequestScope(new RestHookHub.RequestScope() {
            @Override
            public boolean matches(String url, String verb) {
                return url.contains(EMOTICON_PATH_PREFIX) && isTargetRequest(url, verb);
            }

            @Override
            public Object around(String url, String verb, XposedInterface.Chain chain,
                    Object[] args, RestHookHub.Next next) throws Throwable {
                module.ensureFeatureSettings(currentApplication());
                if (!module.isPaidEmoticonFixEnabled()) {
                    return next.proceed(args);
                }
                Uri uri = Uri.parse(url);
                String source = verb + " " + uri.getHost() + normalizePath(uri.getEncodedPath());
                int sequence = requestLogCount.incrementAndGet();
                if (HookApi.shouldSample(sequence, 20, 100)) {
                    module.info("paid emoticon compatible identity enabled: source=" + source
                            + " identity=" + identity()
                            + " appkey=derived-from-mobi-app"
                            + " sample=" + sequence);
                }
                return HookApi.withScope(requestScope, source, () -> next.proceed(args));
            }
        });

        restHub.addCommonParamListener(value -> {
            String source = requestScope.get();
            if (source == null || !module.isPaidEmoticonFixEnabled()) {
                return;
            }
            if (!(value instanceof Map)) {
                module.warn("paid emoticon REST parameters unavailable: source="
                        + source + " value=" + summarize(value));
                return;
            }
            @SuppressWarnings("unchecked")
            Map<Object, Object> parameters = (Map<Object, Object>) value;
            Object oldMobiApp = parameters.get("mobi_app");
            Object oldBuild = parameters.get("build");
            try {
                parameters.put("mobi_app", MOBI_APP);
                parameters.put("appkey", module.invoke(domesticAppKey, null, MOBI_APP));
                parameters.put("build", String.valueOf(BUILD));
                parameters.put("channel", CHANNEL);
                parameters.put("statistics", STATISTICS);
                int sequence = parameterLogCount.incrementAndGet();
                if (HookApi.shouldSample(sequence, 20, 100)) {
                    module.info("paid emoticon REST parameters rewritten: source=" + source
                            + " oldIdentity=" + oldMobiApp + "/" + oldBuild
                            + " newIdentity=" + identity()
                            + " appkey=derived-from-mobi-app"
                            + " sample=" + sequence);
                }
            } catch (Throwable throwable) {
                module.error("paid emoticon REST parameter rewrite failed: source="
                        + source + " oldIdentity=" + oldMobiApp + "/" + oldBuild,
                        throwable);
            }
        });

        restHub.addUserAgentRewriter(original -> {
            String source = requestScope.get();
            if (source == null || !module.isPaidEmoticonFixEnabled()) {
                return original;
            }
            String rewritten = rewriteUserAgent(original);
            if (!original.equals(rewritten) && module.isVerboseLoggingEnabled()) {
                module.debug("paid emoticon REST user agent rewritten: source=" + source);
            }
            return rewritten;
        });
    }

    private static boolean isTargetRequest(String rawUrl, String verb) {
        if (!("GET".equalsIgnoreCase(verb) || "POST".equalsIgnoreCase(verb))) {
            return false;
        }
        try {
            Uri uri = Uri.parse(rawUrl);
            return API_HOST.equalsIgnoreCase(uri.getHost())
                    && normalizePath(uri.getEncodedPath()).startsWith(EMOTICON_PATH_PREFIX);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String normalizePath(String path) {
        if (path == null) {
            return "";
        }
        while (path.startsWith("//")) {
            path = path.substring(1);
        }
        return path;
    }

    private static String rewriteUserAgent(String original) {
        return original
                .replace("BiliDroid/3.20.4", "BiliDroid/" + VERSION_NAME)
                .replace("mobi_app/android_i", "mobi_app/" + MOBI_APP)
                .replace("build/8230800", "build/" + BUILD)
                .replace("innerVer/8230800", "innerVer/" + BUILD)
                .replace("channel/biliintl", "channel/" + CHANNEL);
    }

    private Context currentApplication() {
        return HostApplication.get();
    }

    private static String identity() {
        return MOBI_APP + "/" + BUILD + "/" + CHANNEL + "/version=" + VERSION_NAME;
    }

    private static String summarize(Object value) {
        return value == null ? "null" : value.getClass().getName();
    }

}

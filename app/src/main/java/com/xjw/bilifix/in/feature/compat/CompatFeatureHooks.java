package com.xjw.bilifix.in.feature.compat;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.RestHookHub;
import com.xjw.bilifix.in.core.Setting;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;

/** Non-article compatibility hooks ported from the supplied plug-in. */
public final class CompatFeatureHooks {
    private static final String RELATION_PATH = "/h5/follow";
    private static final String WALLET_PATH = "/pay-v2/payHome";
    private static final String OLD_REGION_PATH = "/x/v2/channel/region/list";
    private static final String NEW_REGION_PATH = "/x/v2/region/index";

    private final HookApi module;
    private final ClassLoader classLoader;
    private final RestHookHub restHub;
    private final Map<Activity, Boolean> walletActivities = Collections.synchronizedMap(
            new WeakHashMap<>());

    private Method cookieSync;
    private Method webViewGetSettings;
    private Method settingsGetUserAgent;
    private Method settingsSetUserAgent;

    public CompatFeatureHooks(HookApi module, ClassLoader classLoader, RestHookHub restHub) {
        this.module = module;
        this.classLoader = classLoader;
        this.restHub = restHub;
    }

    public void install() {
        resolveCookieSync();
        module.installGroup("targeted Web main-process route", this::installWebRouteHook);
        module.installGroup("relation URL builders", this::installRelationBuilderHooks);
        module.installGroup("MWeb relation and wallet bridge", this::installMWebHooks);
        module.installGroup("targeted relation and wallet WebView", this::installWebViewHooks);
        module.installGroup("region endpoint", this::installRegionHook);
    }

    private void installWebRouteHook() throws Throwable {
        Class<?> interceptorClass = module.load(classLoader,
                "com.bilibili.gripper.router.WebGeneralInterceptor");
        Class<?> chainClass = module.load(classLoader,
                "com.bilibili.lib.blrouter.x$a");
        Class<?> requestClass = module.load(classLoader,
                "com.bilibili.lib.blrouter.RouteRequest");
        Class<?> requestBuilderClass = module.load(classLoader,
                "com.bilibili.lib.blrouter.RouteRequest$a");
        Class<?> kotlinFunctionClass = module.load(classLoader, "sf3.l");
        Class<?> urlCarrierClass = module.load(classLoader,
                "com.bilibili.gripper.router.WebGeneralInterceptor$intercept$1");

        Method intercept = module.declaredMethod(interceptorClass, "a", chainClass);
        Method chainGetRequest = module.declaredMethod(chainClass, "a");
        Method chainForward = module.declaredMethod(chainClass, "d", requestClass);
        Method requestGetUri = module.declaredMethod(requestClass, "H0");
        Constructor<?> builderConstructor = requestBuilderClass.getDeclaredConstructor(Uri.class);
        builderConstructor.setAccessible(true);
        Method builderAttachExtras = module.declaredMethod(
                requestBuilderClass, "V", kotlinFunctionClass);
        Method builderBuild = module.declaredMethod(requestBuilderClass, "l");
        Constructor<?> urlCarrierConstructor = urlCarrierClass.getDeclaredConstructor(Uri.class);
        urlCarrierConstructor.setAccessible(true);

        module.addHook("WebGeneralInterceptor target route", intercept, hookChain -> {
            Object routerChain = hookChain.getArg(0);
            try {
                Object originalRequest = module.invoke(chainGetRequest, routerChain);
                Uri originalUri = (Uri) module.invoke(requestGetUri, originalRequest);
                TargetPage target = classify(originalUri);
                if (isEnabled(target)) {
                    Uri mainRoute = Uri.parse("bilibili://web/general/main");
                    Object builder = builderConstructor.newInstance(mainRoute);
                    Object urlCarrier = urlCarrierConstructor.newInstance(originalUri);
                    module.invoke(builderAttachExtras, builder, urlCarrier);
                    Object replacementRequest = module.invoke(builderBuild, builder);
                    Object response = module.invoke(
                            chainForward, routerChain, replacementRequest);
                    module.info("compat Web route forced to main process: "
                            + HookApi.urlForLog(originalUri));
                    return response;
                }
            } catch (Throwable throwable) {
                module.error("targeted Web route failed; original route retained", throwable);
            }
            return hookChain.proceed();
        });
    }

    private void installRelationBuilderHooks() throws Throwable {
        Class<?> builderClass = module.load(classLoader, "com.bilibili.relation.i");
        Method fans = module.declaredMethod(builderClass, "c", long.class, int.class);
        Method following = module.declaredMethod(builderClass, "d", long.class);
        installRelationResultHook("relation fans URI", fans);
        installRelationResultHook("relation following URI", following);
    }

    private void installRelationResultHook(String label, Method method) {
        module.addHook(label, method, hookChain -> {
            Object result = hookChain.proceed();
            if (!module.isOn(Setting.RELATION_FIX) || !(result instanceof Uri)) {
                return result;
            }
            Uri original = (Uri) result;
            Uri fixed = repairRelationUri(original);
            if (!fixed.equals(original)) {
                module.info("relation URI repaired at source: " + HookApi.urlForLog(original));
            }
            return fixed;
        });
    }

    private void installMWebHooks() throws Throwable {
        Class<?> activityClass = module.load(classLoader,
                "tv.danmaku.bili.ui.webview.MWebActivity");
        Method normalizeUri = module.declaredMethod(activityClass, "H9", Uri.class);
        module.addHook("MWebActivity.H9 compatibility", normalizeUri, hookChain -> {
            Object result = hookChain.proceed();
            if (!(result instanceof Uri)) {
                return result;
            }
            Uri original = (Uri) result;
            Uri fixed = original;
            Activity activity = (Activity) hookChain.getThisObject();
            if (isRelationUri(original) && module.isOn(Setting.RELATION_FIX)) {
                fixed = repairRelationUri(original);
                syncHostCookies(activity, "relation-H9");
                module.info("relation H5 normalized: " + HookApi.urlForLog(fixed));
            } else if (isWalletUri(original) && module.isOn(Setting.WALLET_FIX)) {
                walletActivities.put(activity, Boolean.TRUE);
                syncHostCookies(activity, "wallet-H9");
                module.info("wallet H5 normalized: " + HookApi.urlForLog(original));
            }
            return fixed;
        });

        Class<?> bridgeClass = module.load(classLoader,
                "tv.danmaku.bili.ui.webview.MWebActivity$m");
        Field outerActivity = module.declaredField(bridgeClass, "a");
        Method environment = module.declaredMethod(bridgeClass, "a1");
        module.addHook("wallet Web environment", environment, hookChain -> {
            Object result = hookChain.proceed();
            if (!module.isOn(Setting.WALLET_FIX) || !(result instanceof Map)) {
                return result;
            }
            Object outer = outerActivity.get(hookChain.getThisObject());
            Activity activity = outer instanceof Activity ? (Activity) outer : null;
            if (!isWalletActivity(activity)) {
                return result;
            }
            @SuppressWarnings("unchecked")
            Map<Object, Object> values = (Map<Object, Object>) result;
            values.put("mobi_app", "android");
            values.put("appKey", "1d8b6e7d45233436");
            values.put("sdkVersion", "1.5.6");
            values.put("timezone", "Asia/Shanghai");
            values.put("utcOffset", "+08:00");
            values.put("legalRegion", "CN");
            values.put("ipRegion", "CN");
            values.put("alwaysTranslate", Boolean.FALSE);
            syncHostCookies(activity, "wallet-environment");
            module.info("wallet Web environment repaired: keysAdded=8");
            return result;
        });
    }

    private void installWebViewHooks() throws Throwable {
        Class<?> webViewClass = module.load(classLoader,
                "com.bilibili.app.comm.bh.BiliWebView");
        Class<?> settingsClass = module.load(classLoader,
                "com.bilibili.app.comm.bhwebview.api.IBiliWebSettings");
        webViewGetSettings = module.declaredMethod(webViewClass, "getIBiliWebSettings");
        settingsGetUserAgent = module.declaredMethod(settingsClass, "j");
        settingsSetUserAgent = module.declaredMethod(settingsClass, "b", String.class);
        XposedInterface.Hooker hooker = hookChain -> {
            Uri uri = Uri.parse(String.valueOf(hookChain.getArg(0)));
            TargetPage target = classify(uri);
            if (!isEnabled(target)) {
                return hookChain.proceed();
            }
            Uri fixed = target == TargetPage.RELATION ? repairRelationUri(uri) : uri;
            Object[] args = hookChain.getArgs().toArray();
            args[0] = fixed.toString();
            applyDomesticUserAgent(hookChain.getThisObject(), target);
            syncHostCookies(((View) hookChain.getThisObject()).getContext(), "loadUrl");
            module.info("target WebView load: " + HookApi.urlForLog(fixed));
            return hookChain.proceed(args);
        };
        module.addHook("BiliWebView targeted loadUrl",
                module.declaredMethod(webViewClass, "loadUrl", String.class), hooker);
        module.addHook("BiliWebView targeted loadUrl with headers",
                module.declaredMethod(webViewClass, "loadUrl", String.class, Map.class), hooker);
    }

    private void installRegionHook() throws Throwable {
        Class<?> requestClass = module.load(classLoader, "okhttp3.a0");
        Class<?> requestBuilderClass = module.load(classLoader, "okhttp3.a0$a");
        Class<?> httpUrlClass = module.load(classLoader, "okhttp3.t");
        Method newBuilder = module.declaredMethod(requestClass, "i");
        Field urlField = module.declaredField(requestBuilderClass, "a");
        Method build = module.declaredMethod(requestBuilderClass, "b");
        Method parseUrl = module.declaredMethod(httpUrlClass, "l", String.class);
        if (!Modifier.isStatic(parseUrl.getModifiers())) {
            throw new NoSuchMethodException("okhttp3.t.l(String) is not static");
        }

        restHub.addRequestScope(new RestHookHub.RequestScope() {
            @Override
            public boolean matches(String url, String verb) {
                return "GET".equalsIgnoreCase(verb) && url.contains(OLD_REGION_PATH);
            }

            @Override
            public Object around(String url, String verb, XposedInterface.Chain chain,
                    Object[] args, RestHookHub.Next next) throws Throwable {
                if (!module.isOn(Setting.REGION_FIX)) {
                    return next.proceed(args);
                }
                Object[] routed = args;
                try {
                    Uri original = Uri.parse(url);
                    if ("app.bilibili.com".equalsIgnoreCase(original.getHost())
                            && OLD_REGION_PATH.equals(original.getEncodedPath())) {
                        Uri fixed = original.buildUpon().encodedPath(NEW_REGION_PATH).build();
                        Object request = args != null && args.length > 0
                                ? args[0] : chain.getArg(0);
                        Object builder = module.invoke(newBuilder, request);
                        urlField.set(builder, module.invoke(parseUrl, null, fixed.toString()));
                        Object repaired = module.invoke(build, builder);
                        routed = new Object[]{repaired};
                        module.info("region endpoint repaired: " + OLD_REGION_PATH
                                + " -> " + NEW_REGION_PATH);
                    }
                } catch (Throwable throwable) {
                    module.error("region endpoint rewrite failed; original request retained",
                            throwable);
                }
                return next.proceed(routed);
            }
        });
    }

    private Uri repairRelationUri(Uri original) {
        if (!isRelationUri(original)) {
            return original;
        }
        Uri.Builder builder = original.buildUpon();
        if (!"www.bilibili.com".equalsIgnoreCase(original.getHost())) {
            builder.authority("www.bilibili.com");
        }
        if (original.getQueryParameter("exp_symbol") == null) {
            builder.appendQueryParameter("exp_symbol", "-1");
        }
        if (original.getQueryParameter("oflAb") == null) {
            builder.appendQueryParameter("oflAb", "1");
        }
        return builder.build();
    }

    private void applyDomesticUserAgent(Object webView, TargetPage target) {
        try {
            Object settings = module.invoke(webViewGetSettings, webView);
            String userAgent = (String) module.invoke(settingsGetUserAgent, settings);
            if (userAgent != null && userAgent.contains("mobi_app/android_i")) {
                module.invoke(settingsSetUserAgent, settings,
                        userAgent.replace("mobi_app/android_i", "mobi_app/android"));
                module.info("target WebView UA repaired: target=" + target);
            }
        } catch (Throwable throwable) {
            module.error("target WebView UA repair failed: target=" + target, throwable);
        }
    }

    private void resolveCookieSync() {
        try {
            Class<?> cookieClass = module.load(classLoader,
                    "com.bilibili.lib.accounts.cookie.f");
            cookieSync = module.declaredMethod(cookieClass, "l", Context.class);
            module.info("host account Cookie synchronizer resolved");
        } catch (Throwable throwable) {
            module.error("host account Cookie synchronizer unavailable", throwable);
        }
    }

    private void syncHostCookies(Context context, String source) {
        if (cookieSync == null || context == null) {
            return;
        }
        try {
            module.invoke(cookieSync, null, context.getApplicationContext());
            module.debug("host account Cookie synchronized: source=" + source);
        } catch (Throwable throwable) {
            module.error("host account Cookie sync failed: source=" + source, throwable);
        }
    }

    private boolean isWalletActivity(Activity activity) {
        if (activity == null) {
            return false;
        }
        if (Boolean.TRUE.equals(walletActivities.get(activity))) {
            return true;
        }
        Intent intent = activity.getIntent();
        Uri data = intent == null ? null : intent.getData();
        if (isWalletUri(data)) {
            walletActivities.put(activity, Boolean.TRUE);
            return true;
        }
        if (data != null) {
            try {
                for (String key : data.getQueryParameterNames()) {
                    String nested = data.getQueryParameter(key);
                    if (nested != null && isWalletUri(Uri.parse(nested))) {
                        walletActivities.put(activity, Boolean.TRUE);
                        return true;
                    }
                }
            } catch (Throwable throwable) {
                module.debug("wallet nested URI inspection skipped: " + throwable);
            }
        }
        return false;
    }

    private TargetPage classify(Uri uri) {
        if (isRelationUri(uri)) {
            return TargetPage.RELATION;
        }
        if (isWalletUri(uri)) {
            return TargetPage.WALLET;
        }
        return TargetPage.NONE;
    }

    private boolean isEnabled(TargetPage target) {
        return target == TargetPage.RELATION && module.isOn(Setting.RELATION_FIX)
                || target == TargetPage.WALLET && module.isOn(Setting.WALLET_FIX);
    }

    private static boolean isRelationUri(Uri uri) {
        return uri != null && RELATION_PATH.equals(uri.getEncodedPath());
    }

    private static boolean isWalletUri(Uri uri) {
        if (uri == null) {
            return false;
        }
        String path = uri.getEncodedPath();
        return path != null && (path.equals(WALLET_PATH)
                || path.startsWith(WALLET_PATH + "/")
                || path.startsWith("/payplatform/"));
    }

    private enum TargetPage {
        NONE,
        RELATION,
        WALLET
    }
}

package com.xjw.bilifix.in.core;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.libxposed.api.XposedInterface;

public final class RestHookHub {
    private static final String REQUEST_CLASS = "okhttp3.a0";
    private static final String INTERCEPTOR_CLASS = "com.bilibili.okretro.interceptor.a";
    private static final String CONFIG_CLASS = "dc.a";

    @FunctionalInterface
    public interface Next {
        Object proceed(Object[] args) throws Throwable;
    }

    public interface RequestScope {
        boolean matches(String url, String verb);

        Object around(String url, String verb, XposedInterface.Chain chain, Object[] args, Next next)
                throws Throwable;
    }

    @FunctionalInterface
    public interface CommonParamListener {
        void afterAddCommonParam(Object parameters) throws Throwable;
    }

    @FunctionalInterface
    public interface UserAgentRewriter {
        String rewrite(String userAgent) throws Throwable;
    }

    /** Signs a GET query in place of the host; returns null to leave it to the host. */
    @FunctionalInterface
    public interface QuerySigner {
        Object sign(Object interceptor, Map<String, String> parameters) throws Throwable;
    }

    private final HookApi module;
    private final ClassLoader classLoader;
    private final List<RequestScope> requestScopes = new CopyOnWriteArrayList<>();
    private final List<CommonParamListener> commonParamListeners = new CopyOnWriteArrayList<>();
    private final List<UserAgentRewriter> userAgentRewriters = new CopyOnWriteArrayList<>();
    private final List<QuerySigner> querySigners = new CopyOnWriteArrayList<>();
    private final Set<String> installedGroups = new HashSet<>();

    public RestHookHub(HookApi module, ClassLoader classLoader) {
        this.module = module;
        this.classLoader = classLoader;
    }

    public synchronized void addRequestScope(RequestScope scope) {
        requestScopes.add(scope);
    }

    public synchronized void addCommonParamListener(CommonParamListener listener) {
        commonParamListeners.add(listener);
    }

    public synchronized void addUserAgentRewriter(UserAgentRewriter rewriter) {
        userAgentRewriters.add(rewriter);
    }

    public synchronized void addQuerySigner(QuerySigner signer) {
        querySigners.add(signer);
    }

    public synchronized void install() {
        int before = installedGroups.size();
        if (!requestScopes.isEmpty()) {
            installGroup("REST request scope", this::installRequestScopeHook);
        }
        if (!commonParamListeners.isEmpty()) {
            installGroup("REST common parameters", this::installCommonParamHook);
        }
        if (!userAgentRewriters.isEmpty()) {
            installGroup("REST user agent", this::installUserAgentHook);
        }
        if (!querySigners.isEmpty()) {
            installGroup("REST query signer", this::installQuerySignerHook);
        }
        if (installedGroups.size() == before) {
            return;
        }
        module.info("REST shared hooks installed: requestScopes=" + requestScopes.size()
                + " commonParamListeners=" + commonParamListeners.size()
                + " userAgentRewriters=" + userAgentRewriters.size()
                + " querySigners=" + querySigners.size()
                + " groups=" + installedGroups.size());
    }

    private void installRequestScopeHook() throws Throwable {
        Class<?> requestClass = module.load(classLoader, REQUEST_CLASS);
        Class<?> interceptorClass = module.load(classLoader, INTERCEPTOR_CLASS);
        Method requestUrl = module.declaredMethod(requestClass, "l");
        Method requestVerb = module.declaredMethod(requestClass, "h");
        Method intercept = module.declaredMethod(interceptorClass, "intercept", requestClass);

        module.addHook("REST shared request scope", intercept, chain -> {
            Object request = chain.getArg(0);
            String url = String.valueOf(module.invoke(requestUrl, request));
            String verb = String.valueOf(module.invoke(requestVerb, request));
            return runRequest(url, verb, chain, 0, null);
        });
    }

    private void installCommonParamHook() throws Throwable {
        Class<?> interceptorClass = module.load(classLoader, INTERCEPTOR_CLASS);
        // 90 code units: too large to be inlined, so no caller needs deoptimizing.
        Method addCommonParam = module.declaredMethod(
                interceptorClass, "addCommonParam", Map.class);

        module.addHook("REST shared common parameters", addCommonParam, chain -> {
            Object result = chain.proceed();
            Object parameters = chain.getArg(0);
            for (CommonParamListener listener : commonParamListeners) {
                try {
                    listener.afterAddCommonParam(parameters);
                } catch (Throwable throwable) {
                    module.error("REST shared common parameter listener failed", throwable);
                }
            }
            return result;
        });
    }

    private void installUserAgentHook() throws Throwable {
        Class<?> requestBuilderClass = module.load(classLoader, REQUEST_CLASS + "$a");
        Class<?> interceptorClass = module.load(classLoader, INTERCEPTOR_CLASS);
        Class<?> configClass = module.load(classLoader, CONFIG_CLASS);
        Method addHeader = module.declaredMethod(
                interceptorClass, "addHeader", requestBuilderClass);
        Method userAgent = module.declaredMethod(configClass, "c");
        // addHeader calls the short (10 code units) dc.a.c() directly.
        module.deoptimizeFeatureMethod(addHeader);

        module.addHook("REST shared user agent", userAgent, chain -> {
            Object result = chain.proceed();
            if (!(result instanceof String)) {
                return result;
            }
            String value = (String) result;
            for (UserAgentRewriter rewriter : userAgentRewriters) {
                try {
                    String rewritten = rewriter.rewrite(value);
                    if (rewritten != null) {
                        value = rewritten;
                    }
                } catch (Throwable throwable) {
                    module.error("REST shared user agent rewriter failed", throwable);
                }
            }
            return value;
        });
    }

    private void installQuerySignerHook() throws Throwable {
        Class<?> interceptorClass = module.load(classLoader, INTERCEPTOR_CLASS);
        Method signQuery = module.declaredMethod(interceptorClass, "signQuery", Map.class);
        Method addCommonParamToUrl = module.declaredMethod(interceptorClass,
                "addCommonParamToUrl", module.load(classLoader, "okhttp3.t"),
                module.load(classLoader, REQUEST_CLASS + "$a"));
        // signQuery is 5 code units; GET queries reach it from addCommonParamToUrl (53).
        module.deoptimizeFeatureMethod(addCommonParamToUrl);

        module.addHook("REST shared query signer", signQuery, chain -> {
            @SuppressWarnings("unchecked")
            Map<String, String> parameters = (Map<String, String>) chain.getArg(0);
            Object interceptor = chain.getThisObject();
            for (QuerySigner signer : querySigners) {
                try {
                    Object signed = signer.sign(interceptor, parameters);
                    if (signed != null) {
                        return signed;
                    }
                } catch (Throwable throwable) {
                    module.error("REST shared query signer failed; host signature kept",
                            throwable);
                }
            }
            return chain.proceed();
        });
    }

    private Object runRequest(
            String url, String verb, XposedInterface.Chain chain, int index, Object[] args)
            throws Throwable {
        for (int i = index; i < requestScopes.size(); i++) {
            RequestScope scope = requestScopes.get(i);
            if (scope.matches(url, verb)) {
                int next = i + 1;
                return scope.around(url, verb, chain, args,
                        nextArgs -> runRequest(url, verb, chain, next, nextArgs));
            }
        }
        return args == null ? chain.proceed() : chain.proceed(args);
    }

    /** The host's user agent as another client would send it. */
    public static String userAgentAs(String original, String mobiApp, String versionName,
            int build, String channel) {
        return original
                .replace("BiliDroid/3.20.4", "BiliDroid/" + versionName)
                .replace("mobi_app/android_i", "mobi_app/" + mobiApp)
                .replace("build/8230800", "build/" + build)
                .replace("innerVer/8230800", "innerVer/" + build)
                .replace("channel/biliintl", "channel/" + channel);
    }

    private void installGroup(String label, HookApi.ThrowingAction action) {
        if (installedGroups.add(label)) {
            module.installGroup("REST shared " + label, action);
        }
    }
}

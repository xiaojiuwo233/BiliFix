package com.xjw.bilifix.in.feature.search;

import android.util.Base64;

import com.xjw.bilifix.in.core.DexSymbolResolver;
import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.MossHookHub;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Requests domestic results for comprehensive and vertical search. */
public final class SearchResultHooks {
    private static final String DEVICE_HEADER = "x-bili-device-bin";

    private final HookApi module;
    private final ClassLoader classLoader;
    private final MossHookHub mossHookHub;
    private final AtomicBoolean installed = new AtomicBoolean();

    public SearchResultHooks(
            HookApi module, ClassLoader classLoader, DexSymbolResolver symbolResolver) {
        this.module = module;
        this.classLoader = classLoader;
        this.mossHookHub = new MossHookHub(module, classLoader, symbolResolver);
    }

    public void installIfEnabled() {
        if (!module.isDomesticSearchResultsEnabled()
                || !installed.compareAndSet(false, true)) return;

        try {
            Class<?> deviceClass = module.load(classLoader, "com.bapis.bilibili.metadata.device.Device");
            Method parseFrom = module.publicMethod(deviceClass, "parseFrom", byte[].class);
            Method newBuilder = module.publicMethod(deviceClass, "newBuilder", deviceClass);
            Class<?> builderClass = newBuilder.getReturnType();
            Method setMobiApp = module.publicMethod(builderClass, "setMobiApp", String.class);
            Method build = module.publicMethod(builderClass, "build");
            Method toByteArray = module.publicMethod(deviceClass, "toByteArray");

            mossHookHub.installHeaderScope("domestic search results", new MossHookHub.HeaderScope() {
                @Override
                public boolean isEnabled() {
                    return module.isDomesticSearchResultsEnabled();
                }

                @Override
                public boolean matches(Object namespace, Object service, Object method) {
                    return "bilibili.polymer.app.search.v1".equals(namespace)
                            && "Search".equals(service)
                            && ("SearchAll".equals(method) || "SearchByType".equals(method));
                }

                @Override
                public void rewrite(Map<String, String> headers) throws Throwable {
                    if (!module.isDomesticSearchResultsEnabled()) return;

                    String encoded = headers.get(DEVICE_HEADER);
                    if (encoded == null || encoded.isEmpty()) return;

                    byte[] original = Base64.decode(encoded, Base64.DEFAULT);
                    Object device = module.invoke(parseFrom, null, original);
                    Object builder = module.invoke(newBuilder, null, device);
                    module.invoke(setMobiApp, builder, "android");
                    byte[] rewritten = (byte[]) module.invoke(toByteArray, module.invoke(build, builder));
                    headers.put(DEVICE_HEADER, Base64.encodeToString(rewritten, Base64.NO_WRAP));
                    if (module.isVerboseLoggingEnabled()) {
                        module.debug("domestic search results applied");
                    }
                }
            });
        } catch (Throwable throwable) {
            installed.set(false);
            module.error("domestic search results hook unavailable", throwable);
        }
    }
}

package com.xjw.bilifix.in.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runs RPC-scoped rewrites on the per-request header map shared by Kotlin Moss transports. */
public final class MossHookHub {
    private final HookApi module;
    private final ClassLoader classLoader;
    private final DexSymbolResolver symbolResolver;

    public MossHookHub(HookApi module, ClassLoader classLoader, DexSymbolResolver symbolResolver) {
        this.module = module;
        this.classLoader = classLoader;
        this.symbolResolver = symbolResolver;
    }

    public interface HeaderScope {
        boolean isEnabled();

        boolean matches(Object namespace, Object service, Object method);

        void rewrite(Map<String, String> headers) throws Throwable;
    }

    public void installHeaderScope(String label, HeaderScope scope) throws Throwable {
        Class<?> requestClass = module.load(classLoader, "kntr.base.moss.MossInterceptor$e");
        Method headerMap = symbolResolver.resolveMossHeaderMapMethod(requestClass);
        Field descriptor = module.declaredField(requestClass, "b");
        Class<?> descriptorClass = descriptor.getType();
        Field namespace = module.declaredField(descriptorClass, "a");
        Field service = module.declaredField(descriptorClass, "b");
        Field method = module.declaredField(descriptorClass, "c");
        if (namespace.getType() != String.class || service.getType() != String.class
                || method.getType() != String.class) {
            throw new NoSuchFieldException("Kotlin Moss RPC descriptor names changed");
        }

        AtomicBoolean failureLogged = new AtomicBoolean();
        module.addHook(label, headerMap, chain -> {
            Object result = chain.proceed();
            if (!scope.isEnabled() || !(result instanceof Map<?, ?> map)) return result;

            try {
                Object request = chain.getArg(0);
                if (request == null) return result;
                Object rpc = descriptor.get(request);
                if (rpc != null && scope.matches(namespace.get(rpc), service.get(rpc),
                        method.get(rpc))) {
                    @SuppressWarnings("unchecked")
                    Map<String, String> headers = (Map<String, String>) map;
                    scope.rewrite(headers);
                }
            } catch (Throwable throwable) {
                if (failureLogged.compareAndSet(false, true)) {
                    module.warn(label + " rewrite failed: " + throwable.getClass().getSimpleName());
                }
            }
            return result;
        });
    }
}

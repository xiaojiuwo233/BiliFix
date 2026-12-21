package com.xjw.bilifix.in.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import io.github.libxposed.api.XposedInterface;

/** Repairs assembled headers on both transports used by international 3.20.4. */
public final class MossTransportHooks {
    public interface Headers {
        byte[] binary(String name) throws Throwable;
        String ascii(String name) throws Throwable;
        void binary(String name, byte[] value) throws Throwable;
        void ascii(String name, String value) throws Throwable;
    }

    @FunctionalInterface
    public interface Rewriter {
        void rewrite(String source, Headers headers) throws Throwable;
    }

    private final HookApi module;
    private final ClassLoader loader;
    private final List<Scope> scopes = new CopyOnWriteArrayList<>();
    private final AtomicInteger grpcFailures = new AtomicInteger();
    private final AtomicInteger okHttpFailures = new AtomicInteger();

    private static final class Scope {
        final BooleanSupplier enabled;
        final Predicate<String> matches;
        final Rewriter rewriter;

        Scope(BooleanSupplier enabled, Predicate<String> matches, Rewriter rewriter) {
            this.enabled = enabled;
            this.matches = matches;
            this.rewriter = rewriter;
        }
    }

    MossTransportHooks(HookApi module, ClassLoader loader) {
        this.module = module;
        this.loader = loader;
    }

    void add(BooleanSupplier enabled, Predicate<String> matches, Rewriter rewriter) {
        scopes.add(new Scope(enabled, matches, rewriter));
    }

    void installGrpc() throws Throwable {
        Class<?> call = module.load(loader, "io.grpc.internal.m");
        Class<?> descriptor = module.load(loader, "io.grpc.MethodDescriptor");
        Class<?> listener = module.load(loader, "io.grpc.e$a");
        Class<?> headers = module.load(loader, "io.grpc.n0");
        Field methodField = module.declaredField(call, "a");
        if (methodField.getType() != descriptor) {
            throw new NoSuchFieldException("ClientCallImpl.a is not MethodDescriptor");
        }
        Method methodName = module.declaredMethod(descriptor, "c");
        Method start = module.declaredMethod(call, "e", listener, headers);
        GrpcAccess access = new GrpcAccess(module, loader);
        module.addHook("Moss gRPC outgoing headers", start, chain -> {
            String name = null;
            for (Scope scope : scopes) {
                try {
                    if (!scope.enabled.getAsBoolean()) {
                        continue;
                    }
                    if (name == null) {
                        name = (String) module.invoke(
                                methodName, methodField.get(chain.getThisObject()));
                    }
                    if (scope.matches.test(name)) {
                        scope.rewriter.rewrite("grpc-send " + name,
                                access.view(chain.getArg(1)));
                    }
                } catch (Throwable error) {
                    if (HookApi.shouldSample(grpcFailures.incrementAndGet(), 3, 50)) {
                        module.error("Moss gRPC outgoing header rewrite failed", error);
                    }
                }
            }
            // Do not catch a transport error and call proceed a second time.
            return chain.proceed();
        });
    }

    // OkHttpClientPool adds cg1.a (identity) followed by dg1.a (Fawkes).
    // Intercept dg1's chain.proceed(request), after BOTH sets of headers exist.
    void registerOkHttp(MossHookHub hub) throws Throwable {
        Class<?> chainType = module.load(loader, "okhttp3.u$a");
        Class<?> requestType = module.load(loader, "okhttp3.a0");
        Method proceed = module.declaredMethod(chainType, "a", requestType);
        OkHttpAccess access = new OkHttpAccess(module, loader);
        hub.addOkHttpScope(MossHookHub.PART_FAWKES, new MossHookHub.OkHttpScope() {
            @Override
            public boolean matches(String url) {
                for (Scope scope : scopes) {
                    if (scope.enabled.getAsBoolean() && scope.matches.test(url)) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            public Object around(String part, String address, XposedInterface.Chain chain,
                    Object[] args, MossHookHub.Next next) throws Throwable {
                Object original = args != null && args.length > 0 ? args[0] : chain.getArg(0);
                Object proxy;
                try {
                    String source = "okhttp-send " + URI.create(address).getRawPath();
                    proxy = Proxy.newProxyInstance(loader, new Class<?>[]{chainType},
                            (receiver, method, callArgs) -> {
                                if (method.equals(proceed)) {
                                    callArgs[0] = rewriteOkHttp(access, address, source, callArgs[0]);
                                }
                                return module.invoke(method, original,
                                        callArgs == null ? new Object[0] : callArgs);
                            });
                } catch (Throwable error) {
                    logOkHttpFailure(error);
                    return next.proceed(args);
                }
                return next.proceed(new Object[]{proxy});
            }
        });
    }

    private Object rewriteOkHttp(OkHttpAccess access, String address, String source, Object request) {
        for (Scope scope : scopes) {
            try {
                if (scope.enabled.getAsBoolean() && scope.matches.test(address)) {
                    OkHttpAccess.View view = access.view(request);
                    scope.rewriter.rewrite(source, view);
                    request = view.request();
                }
            } catch (Throwable error) {
                logOkHttpFailure(error);
            }
        }
        return request;
    }

    private void logOkHttpFailure(Throwable error) {
        if (HookApi.shouldSample(okHttpFailures.incrementAndGet(), 3, 50)) {
            module.error("Moss OkHttp outgoing header rewrite failed", error);
        }
    }

    private static final class GrpcAccess {
        private final HookApi module;
        private final Method get, discard, put, binaryKey, asciiKey;
        private final Object binaryMarshaller, asciiMarshaller;
        private final Map<String, Object> keys = new HashMap<>();

        GrpcAccess(HookApi module, ClassLoader loader) throws Throwable {
            this.module = module;
            Class<?> headers = module.load(loader, "io.grpc.n0");
            Class<?> key = module.load(loader, "io.grpc.n0$h");
            Class<?> binary = module.load(loader, "io.grpc.n0$f");
            Class<?> ascii = module.load(loader, "io.grpc.n0$d");
            get = module.declaredMethod(headers, "g", key);
            discard = module.declaredMethod(headers, "e", key);
            put = module.declaredMethod(headers, "o", key, Object.class);
            binaryKey = module.declaredMethod(key, "f", String.class, binary);
            asciiKey = module.declaredMethod(key, "e", String.class, ascii);
            binaryMarshaller = module.declaredField(headers, "c").get(null);
            asciiMarshaller = module.declaredField(headers, "d").get(null);
        }

        private synchronized Object key(String name) throws Throwable {
            Object key = keys.get(name);
            if (key == null) {
                boolean binary = name.endsWith("-bin");
                key = module.invoke(binary ? binaryKey : asciiKey, null,
                        name, binary ? binaryMarshaller : asciiMarshaller);
                keys.put(name, key);
            }
            return key;
        }

        Headers view(Object headers) {
            return new Headers() {
                public byte[] binary(String name) throws Throwable {
                    return (byte[]) module.invoke(get, headers, key(name));
                }
                public String ascii(String name) throws Throwable {
                    return (String) module.invoke(get, headers, key(name));
                }
                public void binary(String name, byte[] value) throws Throwable {
                    replace(name, value);
                }
                public void ascii(String name, String value) throws Throwable {
                    replace(name, value);
                }
                private void replace(String name, Object value) throws Throwable {
                    Object key = key(name);
                    module.invoke(discard, headers, key);
                    module.invoke(put, headers, key, value);
                }
            };
        }
    }

    private static final class OkHttpAccess {
        private final HookApi module;
        private final Method get, toBuilder, set, build;

        OkHttpAccess(HookApi module, ClassLoader loader) throws Throwable {
            this.module = module;
            Class<?> request = module.load(loader, "okhttp3.a0");
            Class<?> builder = module.load(loader, "okhttp3.a0$a");
            get = module.declaredMethod(request, "d", String.class);
            toBuilder = module.declaredMethod(request, "i");
            set = module.declaredMethod(builder, "h", String.class, String.class);
            build = module.declaredMethod(builder, "b");
        }

        View view(Object request) { return new View(request); }

        final class View implements Headers {
            private final Object original;
            private Object builder;

            View(Object original) { this.original = original; }

            Object request() throws Throwable {
                return builder == null ? original : module.invoke(build, builder);
            }

            public byte[] binary(String name) throws Throwable {
                String value = ascii(name);
                return value == null ? null : Base64.getDecoder().decode(value);
            }
            public String ascii(String name) throws Throwable {
                return (String) module.invoke(get, request(), name);
            }
            public void binary(String name, byte[] value) throws Throwable {
                ascii(name, Base64.getEncoder().withoutPadding().encodeToString(value));
            }
            public void ascii(String name, String value) throws Throwable {
                if (builder == null) {
                    builder = module.invoke(toBuilder, original);
                }
                module.invoke(set, builder, name, value);
            }
        }
    }
}

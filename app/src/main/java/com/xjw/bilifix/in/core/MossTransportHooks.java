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

/** Rewrites Moss request headers right before sending, on both transports of the host. */
public final class MossTransportHooks {
    public interface Headers {
        byte[] binary(String name) throws Throwable;
        String ascii(String name) throws Throwable;
        void binary(String name, byte[] value) throws Throwable;
        void ascii(String name, String value) throws Throwable;

        /** Replaces fields of a protobuf header, given as pairs of field number and value. */
        default void patch(String name, Object... fieldsAndValues) throws Throwable {
            byte[] original = binary(name);
            if (original != null) {
                binary(name, ProtoWire.withFields(original, fieldsAndValues));
            }
        }
    }

    @FunctionalInterface
    public interface Rewriter {
        void rewrite(Headers headers) throws Throwable;
    }

    private static final class Scope {
        final BooleanSupplier enabled;
        final Predicate<String> matches;
        final Rewriter rewriter;

        Scope(BooleanSupplier enabled, Predicate<String> matches, Rewriter rewriter) {
            this.enabled = enabled;
            this.matches = matches;
            this.rewriter = rewriter;
        }

        boolean wants(String rpc) {
            return enabled.getAsBoolean() && matches.test(rpc);
        }
    }

    private final HookApi module;
    private final ClassLoader loader;
    private final List<Scope> scopes = new CopyOnWriteArrayList<>();
    private final AtomicInteger failures = new AtomicInteger();

    MossTransportHooks(HookApi module, ClassLoader loader) {
        this.module = module;
        this.loader = loader;
    }

    void add(BooleanSupplier enabled, Predicate<String> matches, Rewriter rewriter) {
        scopes.add(new Scope(enabled, matches, rewriter));
    }

    boolean isEmpty() {
        return scopes.isEmpty();
    }

    /** Every header interceptor wraps this call, so it starts with the finished headers. */
    void installGrpc() throws Throwable {
        Class<?> call = module.load(loader, "io.grpc.internal.m");
        Class<?> descriptor = module.load(loader, "io.grpc.MethodDescriptor");
        Field methodField = module.declaredField(call, "a");
        Method methodName = module.declaredMethod(descriptor, "c");
        Method start = module.declaredMethod(call, "e", module.load(loader, "io.grpc.e$a"),
                module.load(loader, "io.grpc.n0"));
        GrpcAccess access = new GrpcAccess(module, loader);
        module.addHook("Moss gRPC outgoing headers", start, chain -> {
            try {
                if (isAnyEnabled()) {
                    String rpc = (String) module.invoke(
                            methodName, methodField.get(chain.getThisObject()));
                    rewrite("gRPC", rpc, access.view(chain.getArg(1)));
                }
            } catch (Throwable error) {
                logFailure(error);
            }
            return chain.proceed();
        });
    }

    /**
     * The host adds its identity interceptor and then dg1.a (Fawkes), so both sets of headers
     * exist in the request dg1.a passes on.
     */
    void installOkHttp() throws Throwable {
        Class<?> chainType = module.load(loader, "okhttp3.u$a");
        Class<?> requestType = module.load(loader, "okhttp3.a0");
        Method intercept = module.declaredMethod(
                module.load(loader, "dg1.a"), "intercept", chainType);
        Method getRequest = module.declaredMethod(chainType, "request");
        Method passOn = module.declaredMethod(chainType, "a", requestType);
        Method getUrl = module.declaredMethod(requestType, "l");
        OkHttpAccess access = new OkHttpAccess(module, loader);
        module.addHook("Moss OkHttp outgoing headers", intercept, chain -> {
            Object[] args = chain.getArgs().toArray();
            Object original = args[0];
            try {
                if (isAnyEnabled()) {
                    Object url = module.invoke(getUrl, module.invoke(getRequest, original));
                    String rpc = URI.create(String.valueOf(url)).getRawPath().substring(1);
                    if (isWanted(rpc)) {
                        args[0] = Proxy.newProxyInstance(loader, new Class<?>[]{chainType},
                                (proxy, method, callArgs) -> {
                                    if (method.equals(passOn)) {
                                        callArgs[0] = rewriteRequest(access, rpc, callArgs[0]);
                                    }
                                    return module.invoke(method, original,
                                            callArgs == null ? new Object[0] : callArgs);
                                });
                    }
                }
            } catch (Throwable error) {
                logFailure(error);
            }
            return chain.proceed(args);
        });
    }

    private Object rewriteRequest(OkHttpAccess access, String rpc, Object request) {
        try {
            OkHttpAccess.View view = access.view(request);
            rewrite("OkHttp", rpc, view);
            return view.request();
        } catch (Throwable error) {
            logFailure(error);
            return request;
        }
    }

    private boolean isAnyEnabled() {
        for (Scope scope : scopes) {
            if (scope.enabled.getAsBoolean()) {
                return true;
            }
        }
        return false;
    }

    private boolean isWanted(String rpc) {
        for (Scope scope : scopes) {
            if (scope.wants(rpc)) {
                return true;
            }
        }
        return false;
    }

    private void rewrite(String transport, String rpc, Headers headers) {
        for (Scope scope : scopes) {
            if (!scope.wants(rpc)) {
                continue;
            }
            try {
                scope.rewriter.rewrite(headers);
                if (module.isVerboseLoggingEnabled()) {
                    module.debug("Moss identity changed: " + transport + ' ' + rpc);
                }
            } catch (Throwable error) {
                logFailure(error);
            }
        }
    }

    private void logFailure(Throwable error) {
        if (HookApi.shouldSample(failures.incrementAndGet(), 3, 50)) {
            module.error("Moss outgoing header rewrite failed", error);
        }
    }

    private static final class GrpcAccess {
        private final HookApi module;
        private final Method get, discard, put, binaryKey, asciiKey;
        private final Field binaryMarshaller, asciiMarshaller;
        private final Map<String, Object> keys = new HashMap<>();

        GrpcAccess(HookApi module, ClassLoader loader) throws Throwable {
            this.module = module;
            Class<?> headers = module.load(loader, "io.grpc.n0");
            Class<?> key = module.load(loader, "io.grpc.n0$h");
            get = module.declaredMethod(headers, "g", key);
            discard = module.declaredMethod(headers, "e", key);
            put = module.declaredMethod(headers, "o", key, Object.class);
            binaryKey = module.declaredMethod(
                    key, "f", String.class, module.load(loader, "io.grpc.n0$f"));
            asciiKey = module.declaredMethod(
                    key, "e", String.class, module.load(loader, "io.grpc.n0$d"));
            binaryMarshaller = module.declaredField(headers, "c");
            asciiMarshaller = module.declaredField(headers, "d");
        }

        private synchronized Object key(String name) throws Throwable {
            Object key = keys.get(name);
            if (key == null) {
                boolean binary = name.endsWith("-bin");
                key = module.invoke(binary ? binaryKey : asciiKey, null,
                        name, (binary ? binaryMarshaller : asciiMarshaller).get(null));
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
            private final Map<String, String> changes = new HashMap<>();

            View(Object original) { this.original = original; }

            Object request() throws Throwable {
                if (changes.isEmpty()) {
                    return original;
                }
                Object builder = module.invoke(toBuilder, original);
                for (Map.Entry<String, String> change : changes.entrySet()) {
                    module.invoke(set, builder, change.getKey(), change.getValue());
                }
                return module.invoke(build, builder);
            }

            public byte[] binary(String name) throws Throwable {
                String value = ascii(name);
                return value == null ? null : Base64.getDecoder().decode(value);
            }
            public String ascii(String name) throws Throwable {
                String changed = changes.get(name);
                return changed != null ? changed : (String) module.invoke(get, original, name);
            }
            public void binary(String name, byte[] value) {
                ascii(name, Base64.getEncoder().withoutPadding().encodeToString(value));
            }
            public void ascii(String name, String value) {
                changes.put(name, value);
            }
        }
    }
}

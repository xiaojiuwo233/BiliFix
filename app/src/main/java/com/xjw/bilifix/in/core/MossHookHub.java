package com.xjw.bilifix.in.core;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import io.github.libxposed.api.XposedInterface;

/** Shares the hooks on Moss calls: around a unary call, and on its headers before sending. */
public final class MossHookHub {
    @FunctionalInterface
    public interface Next {
        Object proceed(Object[] args) throws Throwable;
    }

    public interface UnaryCallScope {
        boolean matches(String fullMethodName);

        Object around(String fullMethodName, XposedInterface.Chain chain, Object[] args, Next next)
                throws Throwable;
    }

    private final HookApi module;
    private final ClassLoader classLoader;
    private final List<UnaryCallScope> unaryCallScopes = new CopyOnWriteArrayList<>();
    private final MossTransportHooks transport;
    private boolean unaryInstalled;
    private boolean transportInstalled;

    public MossHookHub(HookApi module, ClassLoader classLoader) {
        this.module = module;
        this.classLoader = classLoader;
        transport = new MossTransportHooks(module, classLoader);
    }

    public synchronized void addUnaryCallScope(UnaryCallScope scope) {
        unaryCallScopes.add(scope);
    }

    /** Rewrites headers of requests whose RPC, such as {@code pkg.Service/Method}, matches. */
    public synchronized void addOutgoingHeaderRewriter(BooleanSupplier enabled,
            Predicate<String> matches, MossTransportHooks.Rewriter rewriter) {
        transport.add(enabled, matches, rewriter);
    }

    public synchronized void install() {
        if (!unaryInstalled && !unaryCallScopes.isEmpty()) {
            unaryInstalled = true;
            module.installGroup("Moss unary calls", this::installUnaryCallHooks);
        }
        if (!transportInstalled && !transport.isEmpty()) {
            transportInstalled = true;
            module.installGroup("Moss gRPC outgoing headers", transport::installGrpc);
            module.installGroup("Moss OkHttp outgoing headers", transport::installOkHttp);
        }
    }

    private void installUnaryCallHooks() throws Throwable {
        Class<?> descriptorClass = module.load(classLoader, "io.grpc.MethodDescriptor");
        Class<?> messageClass = module.load(
                classLoader, "com.google.protobuf.GeneratedMessageLite");
        Class<?> httpRuleClass = module.load(classLoader, "com.bilibili.lib.moss.api.MossHttpRule");
        Class<?> serviceClass = module.load(
                classLoader, "com.bilibili.lib.moss.api.MossServiceImp");
        Method methodName = module.declaredMethod(descriptorClass, "c");
        Method asyncUnaryCall = module.declaredMethod(serviceClass, "asyncUnaryCall",
                descriptorClass, messageClass,
                module.load(classLoader, "com.bilibili.lib.moss.api.MossResponseHandler"),
                httpRuleClass);
        Method blockingUnaryCall = module.declaredMethod(serviceClass, "blockingUnaryCall",
                descriptorClass, messageClass, httpRuleClass);

        XposedInterface.Hooker hooker = chain -> runUnaryCall(
                (String) module.invoke(methodName, chain.getArg(0)), chain, 0, null);
        module.addHook("Moss async unary call", asyncUnaryCall, hooker);
        module.addHook("Moss blocking unary call", blockingUnaryCall, hooker);
    }

    private Object runUnaryCall(
            String fullMethodName, XposedInterface.Chain chain, int index, Object[] args)
            throws Throwable {
        for (int i = index; i < unaryCallScopes.size(); i++) {
            UnaryCallScope scope = unaryCallScopes.get(i);
            if (scope.matches(fullMethodName)) {
                int next = i + 1;
                return scope.around(fullMethodName, chain, args,
                        nextArgs -> runUnaryCall(fullMethodName, chain, next, nextArgs));
            }
        }
        return args == null ? chain.proceed() : chain.proceed(args);
    }
}

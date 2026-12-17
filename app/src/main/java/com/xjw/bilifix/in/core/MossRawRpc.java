package com.xjw.bilifix.in.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * A host Moss method whose request and response travel as raw protobuf bytes inside
 * {@code com.google.protobuf.Empty}, for RPCs the host has no generated client for.
 * Build it at run time only: it initializes host gRPC classes.
 */
public final class MossRawRpc {
    private final HookApi module;
    private final String fullMethodName;
    private final Object descriptor;
    private final Method parseEmpty;
    private final Method emptyToByteArray;

    public MossRawRpc(HookApi module, ClassLoader classLoader, String fullMethodName)
            throws Throwable {
        this.module = module;
        this.fullMethodName = fullMethodName;

        Class<?> descriptorClass = module.load(classLoader, "io.grpc.MethodDescriptor");
        Class<?> descriptorBuilderClass = module.load(
                classLoader, "io.grpc.MethodDescriptor$b");
        Class<?> methodTypeClass = module.load(
                classLoader, "io.grpc.MethodDescriptor$MethodType");
        Class<?> marshallerClass = module.load(
                classLoader, "io.grpc.MethodDescriptor$c");
        Class<?> emptyClass = module.load(classLoader, "com.google.protobuf.Empty");

        parseEmpty = module.publicMethod(emptyClass, "parseFrom", byte[].class);
        emptyToByteArray = module.publicMethod(emptyClass, "toByteArray");

        Object requestMarshaller = createMarshaller(marshallerClass, emptyClass, true);
        Object responseMarshaller = createMarshaller(marshallerClass, emptyClass, false);

        Method newBuilder = module.publicMethod(descriptorClass, "i");
        Method setType = module.publicMethod(
                descriptorBuilderClass, "f", methodTypeClass);
        Method setName = module.publicMethod(
                descriptorBuilderClass, "b", String.class);
        Method setRequestMarshaller = module.publicMethod(
                descriptorBuilderClass, "c", marshallerClass);
        Method setResponseMarshaller = module.publicMethod(
                descriptorBuilderClass, "d", marshallerClass);
        Method setSampled = module.publicMethod(
                descriptorBuilderClass, "e", boolean.class);
        Method build = module.publicMethod(descriptorBuilderClass, "a");

        Object builder = module.invoke(newBuilder, null);
        @SuppressWarnings({"rawtypes", "unchecked"})
        Object unary = Enum.valueOf((Class<? extends Enum>) methodTypeClass, "UNARY");
        module.invoke(setType, builder, unary);
        module.invoke(setName, builder, fullMethodName);
        module.invoke(setSampled, builder, true);
        module.invoke(setRequestMarshaller, builder, requestMarshaller);
        module.invoke(setResponseMarshaller, builder, responseMarshaller);
        descriptor = module.invoke(build, builder);
    }

    public Object descriptor() {
        return descriptor;
    }

    /** Wraps request bytes in a message the host Moss service accepts. */
    public Object message(byte[] bytes) throws Throwable {
        return module.invoke(parseEmpty, null, bytes);
    }

    /** Returns the raw bytes of a response delivered through this method. */
    public byte[] bytes(Object message) throws Throwable {
        return message == null ? new byte[0] : (byte[]) module.invoke(emptyToByteArray, message);
    }

    private Object createMarshaller(Class<?> marshallerClass, Class<?> emptyClass,
            boolean request) {
        return Proxy.newProxyInstance(
                marshallerClass.getClassLoader(),
                new Class<?>[]{marshallerClass},
                (proxy, method, args) -> {
                    String methodName = method.getName();
                    if ("a".equals(methodName) && args != null && args.length == 1) {
                        return new ByteArrayInputStream(
                                (byte[]) module.invoke(emptyToByteArray, args[0]));
                    }
                    if ("c".equals(methodName) && args != null && args.length == 1) {
                        byte[] bytes = readAll((InputStream) args[0]);
                        return module.invoke(parseEmpty, null, bytes);
                    }
                    if ("toString".equals(methodName)) {
                        return "BiliFix " + fullMethodName
                                + (request ? " request" : " response") + " marshaller";
                    }
                    if ("hashCode".equals(methodName)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(methodName)) {
                        return args != null && args.length == 1 && proxy == args[0];
                    }
                    if (method.getReturnType() == emptyClass) {
                        return module.invoke(parseEmpty, null, new byte[0]);
                    }
                    return null;
                });
    }

    private static byte[] readAll(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = input.read(buffer)) != -1) {
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }
}

package com.xjw.bilifix.in.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;

/**
 * A host Moss method whose request and response travel as raw protobuf bytes inside
 * {@code com.google.protobuf.Empty}, for RPCs the host has no generated client for.
 * Build it at run time only: it initializes host gRPC classes.
 */
public final class MossRawRpc {
    private final HookApi module;
    private final Object descriptor;
    private final Method parseEmpty;
    private final Method emptyToByteArray;

    public MossRawRpc(HookApi module, ClassLoader classLoader, String fullMethodName)
            throws Throwable {
        this.module = module;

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

        // The interface has two methods: "a" writes a message and "c" reads one.
        Object marshaller = HookApi.implement(marshallerClass, (proxy, method, args) ->
                "a".equals(method.getName())
                        ? new ByteArrayInputStream(bytes(args[0]))
                        : message(readAll((InputStream) args[0])));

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
        module.invoke(setRequestMarshaller, builder, marshaller);
        module.invoke(setResponseMarshaller, builder, marshaller);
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

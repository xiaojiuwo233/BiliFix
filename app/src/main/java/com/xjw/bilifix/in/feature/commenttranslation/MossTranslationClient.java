package com.xjw.bilifix.in.feature.commenttranslation;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.MossRawRpc;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Calls TranslateReply through the host Moss service and its authenticated middlewares. */
final class MossTranslationClient {
    private static final String FULL_METHOD_NAME =
            "bilibili.main.community.reply.v1.Reply/TranslateReply";

    private final HookApi module;
    private final Object mossService;
    private final MossRawRpc rpc;
    private final Method blockingUnaryCall;

    MossTranslationClient(HookApi module, ClassLoader classLoader) throws Throwable {
        this.module = module;

        Class<?> replyMossClass = module.load(
                classLoader, "com.bapis.bilibili.main.community.reply.v1.ReplyMoss");
        Object replyMoss = replyMossClass.getConstructor().newInstance();
        Field serviceField = module.declaredField(replyMossClass, "service");
        mossService = serviceField.get(replyMoss);

        rpc = new MossRawRpc(module, classLoader, FULL_METHOD_NAME);
        Class<?> descriptorClass = module.load(classLoader, "io.grpc.MethodDescriptor");
        Class<?> generatedMessageClass = module.load(
                classLoader, "com.google.protobuf.GeneratedMessageLite");
        Class<?> httpRuleClass = module.load(
                classLoader, "com.bilibili.lib.moss.api.MossHttpRule");
        blockingUnaryCall = module.publicMethod(
                mossService.getClass(), "blockingUnaryCall", descriptorClass,
                generatedMessageClass, httpRuleClass);
        module.info("comment translation Moss client ready: method=" + FULL_METHOD_NAME
                + " service=" + mossService.getClass().getName());
    }

    TranslateReplyCodec.TranslationPayload translate(long type, long oid, long rpid)
            throws Throwable {
        long startedAt = android.os.SystemClock.elapsedRealtime();
        byte[] requestBytes = TranslateReplyCodec.encodeRequest(type, oid, rpid);
        Object request = rpc.message(requestBytes);
        module.info("comment translation request started: type=" + type
                + " oid=" + oid + " rpid=" + rpid
                + " requestBytes=" + requestBytes.length);
        Object response = module.invoke(
                blockingUnaryCall, mossService, rpc.descriptor(), request, null);
        TranslateReplyCodec.TranslationPayload payload =
                TranslateReplyCodec.decodeResponse(rpc.bytes(response), rpid);
        module.info("comment translation response received: type=" + type
                + " oid=" + oid + " rpid=" + rpid
                + " elapsedMs="
                + (android.os.SystemClock.elapsedRealtime() - startedAt)
                + " responseBytes=" + payload.responseBytes
                + " responseRpids=" + payload.responseRpids
                + " translatedChars="
                + (payload.message == null ? 0 : payload.message.length()));
        return payload;
    }
}

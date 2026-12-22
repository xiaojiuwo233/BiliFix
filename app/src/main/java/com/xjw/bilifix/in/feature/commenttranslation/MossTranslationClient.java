package com.xjw.bilifix.in.feature.commenttranslation;

import android.os.SystemClock;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.MossRawRpc;
import com.xjw.bilifix.in.core.ProtoWire;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;

/** Calls TranslateReply through the host Moss service and its authenticated middlewares. */
final class MossTranslationClient {
    private final HookApi module;
    private final MossRawRpc rpc;
    private final Object service;
    private final Method blockingUnaryCall;

    MossTranslationClient(HookApi module, ClassLoader classLoader) throws Throwable {
        this.module = module;
        rpc = new MossRawRpc(module, classLoader,
                "bilibili.main.community.reply.v1.Reply/TranslateReply");
        Class<?> replyMoss = module.load(
                classLoader, "com.bapis.bilibili.main.community.reply.v1.ReplyMoss");
        service = module.declaredField(replyMoss, "service")
                .get(replyMoss.getConstructor().newInstance());
        blockingUnaryCall = module.publicMethod(service.getClass(), "blockingUnaryCall",
                module.load(classLoader, "io.grpc.MethodDescriptor"),
                module.load(classLoader, "com.google.protobuf.GeneratedMessageLite"),
                module.load(classLoader, "com.bilibili.lib.moss.api.MossHttpRule"));
    }

    /** Returns the translated comment, or an empty string when the server sent none. */
    String translate(long type, long oid, long rpid) throws Throwable {
        long startedAt = SystemClock.elapsedRealtime();
        // TranslateReplyReq{type=1, oid=2, rpids=3 (packed)}
        ByteArrayOutputStream rpids = new ByteArrayOutputStream(10);
        ProtoWire.writeVarint(rpids, rpid);
        ByteArrayOutputStream request = new ByteArrayOutputStream(32);
        ProtoWire.writeVarintField(request, 1, type);
        ProtoWire.writeVarintField(request, 2, oid);
        ProtoWire.writeBytesField(request, 3, rpids.toByteArray());

        byte[] response = rpc.bytes(module.invoke(blockingUnaryCall, service,
                rpc.descriptor(), rpc.message(request.toByteArray()), null));
        // TranslateReplyResp{map<rpid, ReplyInfo>=1}, ReplyInfo{translated_content=17},
        // Content{message=1}; the map holds the one comment asked for.
        String text = ProtoWire.stringAt(response, 1, 2, 17, 1).trim();
        module.info("comment translation answered: rpid=" + rpid + " chars=" + text.length()
                + " ms=" + (SystemClock.elapsedRealtime() - startedAt));
        return text;
    }
}

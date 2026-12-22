package com.xjw.bilifix.in.feature.comment;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.MossHookHub;
import com.xjw.bilifix.in.core.MossRawRpc;
import com.xjw.bilifix.in.core.ProtoWire;
import com.xjw.bilifix.in.core.Setting;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;

/** Loads the folded comments the server offers after the last page of a comment list. */
public final class FoldedCommentHooks {
    private static final String FOLD_LIST = "bilibili.main.community.reply.v1.Reply/FoldList";
    // Offsets with this prefix are ours and must never reach the server.
    private static final String MARKER = "bilifix-fold:";
    private static final String PREV_MARKER = MARKER + "prev";
    private static final int MIXED_CARD_FOLD = 2;

    private enum Kind {
        // Reply template: subject_control, mode, mode_text, session_id of the last real page.
        MAIN("bilibili.main.community.reply.v1.Reply/MainList", 4, 10, 20, 27,
                new int[]{3, 18, 19, 21}),
        DETAIL("bilibili.main.community.reply.v1.Reply/DetailList", 9, 8, 8, 11,
                new int[]{2, 6, 7, 9});

        final String rpc;
        final int requestExtra;
        final int requestPagination;
        final int replyPagination;
        final int replyMixedCards;
        final int[] replyTemplate;

        Kind(String rpc, int requestExtra, int requestPagination, int replyPagination,
                int replyMixedCards, int[] replyTemplate) {
            this.rpc = rpc;
            this.requestExtra = requestExtra;
            this.requestPagination = requestPagination;
            this.replyPagination = replyPagination;
            this.replyMixedCards = replyMixedCards;
            this.replyTemplate = replyTemplate;
        }

        static Kind of(String rpc) {
            return MAIN.rpc.equals(rpc) ? MAIN : DETAIL.rpc.equals(rpc) ? DETAIL : null;
        }

        boolean inTemplate(int field) {
            for (int candidate : replyTemplate) {
                if (candidate == field) {
                    return true;
                }
            }
            return false;
        }
    }

    private final HookApi module;
    private final ClassLoader classLoader;
    private final MossHookHub mossHub;
    private final Object rpcLock = new Object();
    private final AtomicInteger offerSequence = new AtomicInteger();
    private final AtomicInteger pageSequence = new AtomicInteger();
    private final AtomicInteger failures = new AtomicInteger();

    private Class<?> handlerClass;
    private Method onNext;
    private Method onCompleted;
    private Method toByteArray;
    private Method asyncUnaryCall;
    private Method nextOffset;
    private Method mainPagination;
    private Method mainParse;
    private Method detailPagination;
    private Method detailParse;
    private volatile MossRawRpc foldRpc;

    public FoldedCommentHooks(HookApi module, ClassLoader classLoader, MossHookHub mossHub) {
        this.module = module;
        this.classLoader = classLoader;
        this.mossHub = mossHub;
    }

    public void install() {
        module.installGroup("folded comments", this::installScope);
    }

    private void installScope() throws Throwable {
        handlerClass = module.load(classLoader, "com.bilibili.lib.moss.api.MossResponseHandler");
        onNext = module.publicMethod(handlerClass, "onNext", Object.class);
        onCompleted = module.publicMethod(handlerClass, "onCompleted");
        Class<?> messageClass = module.load(classLoader, "com.google.protobuf.GeneratedMessageLite");
        toByteArray = module.publicMethod(messageClass, "toByteArray");
        asyncUnaryCall = module.declaredMethod(
                module.load(classLoader, "com.bilibili.lib.moss.api.MossServiceImp"),
                "asyncUnaryCall", module.load(classLoader, "io.grpc.MethodDescriptor"),
                messageClass, handlerClass,
                module.load(classLoader, "com.bilibili.lib.moss.api.MossHttpRule"));
        nextOffset = module.declaredMethod(module.load(
                classLoader, "com.bapis.bilibili.pagination.FeedPaginationReply"), "getNextOffset");
        Class<?> mainReply = module.load(
                classLoader, "com.bapis.bilibili.main.community.reply.v1.MainListReply");
        mainPagination = module.declaredMethod(mainReply, "getPaginationReply");
        mainParse = module.declaredMethod(mainReply, "parseFrom", byte[].class);
        Class<?> detailReply = module.load(
                classLoader, "com.bapis.bilibili.main.community.reply.v1.DetailListReply");
        detailPagination = module.declaredMethod(detailReply, "getPaginationReply");
        detailParse = module.declaredMethod(detailReply, "parseFrom", byte[].class);

        mossHub.addUnaryCallScope(new MossHookHub.UnaryCallScope() {
            @Override
            public boolean matches(String fullMethodName) {
                return Kind.of(fullMethodName) != null;
            }

            @Override
            public Object around(String fullMethodName, XposedInterface.Chain chain,
                    Object[] args, MossHookHub.Next next) throws Throwable {
                return aroundList(Kind.of(fullMethodName), chain, args, next);
            }
        });
    }

    private Object aroundList(Kind kind, XposedInterface.Chain chain, Object[] args,
            MossHookHub.Next next) throws Throwable {
        Object[] current = args != null ? args : chain.getArgs().toArray();
        // Only the asynchronous form carries a handler; blocking calls stay untouched.
        if (current.length != 4 || !handlerClass.isInstance(current[2])) {
            return next.proceed(args);
        }
        Request request;
        try {
            request = Request.parse(kind, (byte[]) module.invoke(toByteArray, current[1]));
        } catch (Throwable throwable) {
            logFailure("folded comments request unreadable; call left to host", throwable);
            return next.proceed(args);
        }
        if (request.offset.startsWith(MARKER)) {
            loadFoldPage(kind, chain.getThisObject(), request, current[2]);
            return null;
        }
        if (!module.isOn(Setting.FOLDED_COMMENTS)) {
            return next.proceed(args);
        }
        Object handler = current[2];
        Object[] wrapped = current.clone();
        try {
            wrapped[2] = Proxy.newProxyInstance(handlerClass.getClassLoader(),
                    new Class<?>[]{handlerClass}, (proxy, method, methodArgs) -> {
                        switch (method.getName()) {
                            case "onNext":
                                return module.invoke(
                                        method, handler, offerFolded(kind, methodArgs[0]));
                            case "hashCode":
                                return System.identityHashCode(proxy);
                            case "equals":
                                return proxy == methodArgs[0];
                            case "toString":
                                return "BiliFixFoldedComments(" + handler + ")";
                            default:
                                return module.invoke(method, handler, methodArgs);
                        }
                    });
        } catch (Throwable throwable) {
            logFailure("folded comments handler not wrapped; call left to host", throwable);
            return next.proceed(args);
        }
        return next.proceed(wrapped);
    }

    /** Turns a last page that carries a fold card into one whose next offset loads it. */
    private Object offerFolded(Kind kind, Object reply) {
        if (reply == null || !module.isOn(Setting.FOLDED_COMMENTS)) {
            return reply;
        }
        try {
            Object pagination = module.invoke(
                    kind == Kind.MAIN ? mainPagination : detailPagination, reply);
            String next = (String) module.invoke(nextOffset, pagination);
            if (next != null && !next.isEmpty()) {
                return reply;
            }
            byte[] bytes = (byte[]) module.invoke(toByteArray, reply);
            String marker = foldMarker(kind, bytes);
            if (marker == null) {
                return reply;
            }
            // A repeated message field merges on parse, so only next_offset changes.
            ByteArrayOutputStream patched = new ByteArrayOutputStream(bytes.length + 512);
            patched.write(bytes, 0, bytes.length);
            ByteArrayOutputStream pagingPatch = new ByteArrayOutputStream(512);
            ProtoWire.writeStringField(pagingPatch, 1, marker);
            ProtoWire.writeBytesField(patched, kind.replyPagination, pagingPatch.toByteArray());
            Object result = module.invoke(
                    kind == Kind.MAIN ? mainParse : detailParse, null, patched.toByteArray());
            if (HookApi.shouldSample(offerSequence.incrementAndGet(), 5, 50)) {
                module.info("folded comments offered: kind=" + kind);
            }
            return result;
        } catch (Throwable throwable) {
            logFailure("folded comments offer failed; page kept", throwable);
            return reply;
        }
    }

    /**
     * Returns "prefix + pageSize:template:offset" for the page's fold card, or null. The
     * template keeps the page's own subject control and session, which hosts reapply per page.
     */
    private static String foldMarker(Kind kind, byte[] reply) {
        String spec = null;
        ByteArrayOutputStream template = new ByteArrayOutputStream(512);
        ProtoWire.Reader reader = new ProtoWire.Reader(reply);
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wireType = tag & 7;
            if (field == kind.replyMixedCards && wireType == ProtoWire.LENGTH_DELIMITED) {
                String cardSpec = foldSpec(reader.readBytes());
                if (spec == null) {
                    spec = cardSpec;
                }
            } else if (kind.inTemplate(field) && wireType == ProtoWire.LENGTH_DELIMITED) {
                ProtoWire.writeBytesField(template, field, reader.readBytes());
            } else if (kind.inTemplate(field) && wireType == ProtoWire.VARINT) {
                ProtoWire.writeVarintField(template, field, reader.readVarint());
            } else {
                reader.skipField(wireType);
            }
        }
        if (spec == null) {
            return null;
        }
        int separator = spec.indexOf(':');
        return MARKER + spec.substring(0, separator) + ':'
                + Base64.getUrlEncoder().withoutPadding().encodeToString(template.toByteArray())
                + ':' + spec.substring(separator + 1);
    }

    /** MixedCard{type=1, fold=5}, FoldCard{fold_pagination=2}, FeedPagination{size=1, offset=2}. */
    private static String foldSpec(byte[] card) {
        long type = 0;
        byte[] fold = null;
        ProtoWire.Reader reader = new ProtoWire.Reader(card);
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            if (tag == (1 << 3)) {
                type = reader.readVarint();
            } else if (tag == ((5 << 3) | ProtoWire.LENGTH_DELIMITED)) {
                fold = reader.readBytes();
            } else {
                reader.skipField(tag & 7);
            }
        }
        if (type != MIXED_CARD_FOLD || fold == null) {
            return null;
        }
        byte[] pagination = null;
        reader = new ProtoWire.Reader(fold);
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            if (tag == ((2 << 3) | ProtoWire.LENGTH_DELIMITED)) {
                pagination = reader.readBytes();
            } else {
                reader.skipField(tag & 7);
            }
        }
        if (pagination == null) {
            return null;
        }
        long pageSize = 0;
        String offset = "";
        reader = new ProtoWire.Reader(pagination);
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            if (tag == (1 << 3)) {
                pageSize = reader.readVarint();
            } else if (tag == ((2 << 3) | ProtoWire.LENGTH_DELIMITED)) {
                offset = reader.readString();
            } else {
                reader.skipField(tag & 7);
            }
        }
        return offset.isEmpty() ? null : pageSize + ":" + offset;
    }

    private void loadFoldPage(Kind kind, Object service, Request request, Object handler) {
        AtomicBoolean answered = new AtomicBoolean();
        byte[] template = new byte[0];
        try {
            String[] parts = request.offset.substring(MARKER.length()).split(":", 3);
            if (parts.length != 3 || parts[2].isEmpty()) {
                answer(answered, handler, kind, page(kind, template, null, ""));
                return;
            }
            long pageSize = Long.parseLong(parts[0]);
            String encodedTemplate = parts[1];
            template = Base64.getUrlDecoder().decode(encodedTemplate);
            String offset = parts[2];
            ByteArrayOutputStream pagination = new ByteArrayOutputStream(64);
            ProtoWire.writeVarintField(pagination, 1, pageSize);
            ProtoWire.writeStringField(pagination, 2, offset);
            ByteArrayOutputStream foldRequest = new ByteArrayOutputStream(128);
            ProtoWire.writeVarintField(foldRequest, 1, request.oid);
            ProtoWire.writeVarintField(foldRequest, 2, request.type);
            ProtoWire.writeStringField(foldRequest, 3, request.extra);
            ProtoWire.writeBytesField(foldRequest, 4, pagination.toByteArray());

            MossRawRpc rpc = foldRpc();
            byte[] pageTemplate = template;
            Object foldHandler = Proxy.newProxyInstance(handlerClass.getClassLoader(),
                    new Class<?>[]{handlerClass}, (proxy, method, methodArgs) -> {
                        switch (method.getName()) {
                            case "onNext":
                            case "onNextForAck":
                                byte[] pageBytes;
                                try {
                                    pageBytes = foldPage(kind, rpc.bytes(methodArgs[0]),
                                            pageTemplate, pageSize, encodedTemplate, offset);
                                } catch (Throwable throwable) {
                                    logFailure("folded comments page unreadable; list ended",
                                            throwable);
                                    pageBytes = page(kind, pageTemplate, null, "");
                                }
                                answer(answered, handler, kind, pageBytes);
                                return "onNextForAck".equals(method.getName()) ? 0L : null;
                            case "onError":
                                logFailure("folded comments request failed; list ended",
                                        methodArgs[0] instanceof Throwable
                                                ? (Throwable) methodArgs[0] : null);
                                answer(answered, handler, kind,
                                        page(kind, pageTemplate, null, ""));
                                return null;
                            case "hashCode":
                                return System.identityHashCode(proxy);
                            case "equals":
                                return proxy == methodArgs[0];
                            case "toString":
                                return "BiliFixFoldList(" + handler + ")";
                            default:
                                // onCompleted is sent by answer(); the rest carry nothing.
                                return null;
                        }
                    });
            module.invoke(asyncUnaryCall, service, rpc.descriptor(),
                    rpc.message(foldRequest.toByteArray()), foldHandler, null);
        } catch (Throwable throwable) {
            logFailure("folded comments request not sent; list ended", throwable);
            try {
                answer(answered, handler, kind, page(kind, template, null, ""));
            } catch (Throwable answerFailure) {
                logFailure("folded comments end page not delivered", answerFailure);
            }
        }
    }

    /** Delivers exactly one page and completion to the host's handler. */
    private void answer(AtomicBoolean answered, Object handler, Kind kind, byte[] pageBytes)
            throws Throwable {
        if (!answered.compareAndSet(false, true)) {
            return;
        }
        Object reply = module.invoke(kind == Kind.MAIN ? mainParse : detailParse, null, pageBytes);
        module.invoke(onNext, handler, reply);
        module.invoke(onCompleted, handler);
    }

    /** FoldListResp{replies=1, pagination_reply=2} as a list page built on the template. */
    private byte[] foldPage(Kind kind, byte[] response, byte[] template, long pageSize,
            String encodedTemplate, String requestedOffset) {
        List<byte[]> replies = new ArrayList<>();
        String next = "";
        ProtoWire.Reader reader = new ProtoWire.Reader(response);
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            if ((tag & 7) != ProtoWire.LENGTH_DELIMITED) {
                reader.skipField(tag & 7);
            } else if (field == 1) {
                replies.add(reader.readBytes());
            } else if (field == 2) {
                ProtoWire.Reader pagination = new ProtoWire.Reader(reader.readBytes());
                while (pagination.hasRemaining()) {
                    int pageTag = pagination.readTag();
                    if (pageTag == ((1 << 3) | ProtoWire.LENGTH_DELIMITED)) {
                        next = pagination.readString();
                    } else {
                        pagination.skipField(pageTag & 7);
                    }
                }
            } else {
                reader.skipField(tag & 7);
            }
        }
        if (next.equals(requestedOffset)) {
            // A cursor that does not advance would reload this page forever.
            next = "";
        }
        if (HookApi.shouldSample(pageSequence.incrementAndGet(), 5, 50)) {
            module.info("folded comments page loaded: kind=" + kind
                    + " replies=" + replies.size() + " more=" + !next.isEmpty());
        }
        return page(kind, template, replies, next.isEmpty()
                ? "" : MARKER + pageSize + ':' + encodedTemplate + ':' + next);
    }

    /** A later page: the non-empty previous offset keeps hosts from adding list headers. */
    private static byte[] page(Kind kind, byte[] template, List<byte[]> replies,
            String nextMarker) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(1024);
        output.write(template, 0, template.length);
        if (kind == Kind.MAIN) {
            if (replies != null) {
                for (byte[] reply : replies) {
                    ProtoWire.writeBytesField(output, 2, reply);
                }
            }
        } else {
            ByteArrayOutputStream root = new ByteArrayOutputStream(1024);
            if (replies != null) {
                for (byte[] reply : replies) {
                    ProtoWire.writeBytesField(root, 1, reply);
                }
            }
            ProtoWire.writeBytesField(output, 3, root.toByteArray());
        }
        ByteArrayOutputStream pagination = new ByteArrayOutputStream(512);
        ProtoWire.writeStringField(pagination, 1, nextMarker);
        ProtoWire.writeStringField(pagination, 2, PREV_MARKER);
        ProtoWire.writeBytesField(output, kind.replyPagination, pagination.toByteArray());
        return output.toByteArray();
    }

    private MossRawRpc foldRpc() throws Throwable {
        MossRawRpc current = foldRpc;
        if (current != null) {
            return current;
        }
        synchronized (rpcLock) {
            if (foldRpc == null) {
                foldRpc = new MossRawRpc(module, classLoader, FOLD_LIST);
            }
            return foldRpc;
        }
    }

    private void logFailure(String message, Throwable throwable) {
        if (HookApi.shouldSample(failures.incrementAndGet(), 3, 50)) {
            if (throwable == null) {
                module.warn(message);
            } else {
                module.error(message, throwable);
            }
        }
    }

    private static final class Request {
        long oid;
        long type;
        String extra = "";
        String offset = "";

        static Request parse(Kind kind, byte[] bytes) {
            Request request = new Request();
            ProtoWire.Reader reader = new ProtoWire.Reader(bytes);
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                int field = tag >>> 3;
                int wireType = tag & 7;
                if (wireType == ProtoWire.VARINT && field == 1) {
                    request.oid = reader.readVarint();
                } else if (wireType == ProtoWire.VARINT && field == 2) {
                    request.type = reader.readVarint();
                } else if (wireType == ProtoWire.LENGTH_DELIMITED
                        && field == kind.requestExtra) {
                    request.extra = reader.readString();
                } else if (wireType == ProtoWire.LENGTH_DELIMITED
                        && field == kind.requestPagination) {
                    ProtoWire.Reader pagination = new ProtoWire.Reader(reader.readBytes());
                    while (pagination.hasRemaining()) {
                        int pageTag = pagination.readTag();
                        if (pageTag == ((2 << 3) | ProtoWire.LENGTH_DELIMITED)) {
                            request.offset = pagination.readString();
                        } else {
                            pagination.skipField(pageTag & 7);
                        }
                    }
                } else {
                    reader.skipField(wireType);
                }
            }
            return request;
        }
    }
}

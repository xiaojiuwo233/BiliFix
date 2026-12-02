package com.xjw.bilifix.in.feature.article;

import android.content.Context;
import android.net.Uri;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.HookApi.ThrowingSupplier;
import com.xjw.bilifix.in.core.HostApplication;
import com.xjw.bilifix.in.core.MossHookHub;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;

/** Restores Opus cards filtered from the legacy client's dynamic feeds. */
public final class DynamicArticleIdentityHooks {
    private static final String FAWKES_POLICY = "preserve-host-appkey";
    private static final String DYNAMIC_SERVICE =
            "bilibili.app.dynamic.v2.Dynamic/";
    private static final Set<String> DYNAMIC_READ_METHODS = immutableSet(
            "DynAll",
            "DynAllPersonal",
            "DynDetail",
            "DynDetails",
            "DynFriend",
            "DynSearch",
            "DynServerDetails",
            "DynSpace",
            "DynSpaceSearchDetails",
            "DynUnLoginRcmd",
            "DynVideo",
            "DynVideoPersonal");

    private final HookApi module;
    private final ClassLoader classLoader;
    private final MossHookHub mossHub;
    private final ThreadLocal<String> requestScope = new ThreadLocal<>();
    private final Map<Object, String> dynamicCallScopes =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final AtomicInteger requestLogCount = new AtomicInteger();
    private final AtomicInteger identityLogCount = new AtomicInteger();
    private final AtomicInteger followingRequestLogCount = new AtomicInteger();
    private final AtomicInteger followingFailureLogCount = new AtomicInteger();
    private final AtomicInteger transportRepairLogCount = new AtomicInteger();
    private final AtomicInteger transportIdentityLogCount = new AtomicInteger();

    public DynamicArticleIdentityHooks(
            HookApi module, ClassLoader classLoader, MossHookHub mossHub) {
        this.module = module;
        this.classLoader = classLoader;
        this.mossHub = mossHub;
    }

    public void install() {
        module.installGroup("dynamic read request identity", this::installMossIdentityHooks);
        module.installGroup("following most-visited live entries",
                () -> new FollowingLiveEntriesHooks(module, classLoader, mossHub).install());
        module.installGroup("following feed DynAll entry", this::installFollowingFeedEntryHook);
        module.installGroup("following feed load scope", this::installFollowingFeedLoadScope);
    }

    private void installFollowingFeedEntryHook() throws Throwable {
        Class<?> mossClass = module.load(
                classLoader, "com.bapis.bilibili.app.dynamic.v2.DynamicMoss");
        Class<?> requestClass = module.load(
                classLoader, "com.bapis.bilibili.app.dynamic.v2.DynAllReq");
        Class<?> continuationClass = module.load(classLoader, "kotlin.coroutines.c");
        Class<?> serviceKtxClass = module.load(
                classLoader, "com.bapis.bilibili.app.dynamic.v2.DynamicMossKtxKt");
        Method suspendDynAll = module.declaredMethod(
                serviceKtxClass, "suspendDynAll",
                mossClass, requestClass, continuationClass);
        Method getPage = module.publicMethod(requestClass, "getPage");
        Method getRefreshTypeValue = module.publicMethod(
                requestClass, "getRefreshTypeValue");
        Method getOffset = module.publicMethod(requestClass, "getOffset");
        Method getUpdateBaseline = module.publicMethod(
                requestClass, "getUpdateBaseline");

        module.addHook("Dynamic article following suspendDynAll", suspendDynAll, hookChain -> {
            module.ensureFeatureSettings(currentApplication());
            if (module.isDynamicArticleFixEnabled() && module.isVerboseLoggingEnabled()) {
                try {
                    logFollowingRequest(
                            hookChain.getArg(1), getPage, getRefreshTypeValue,
                            getOffset, getUpdateBaseline);
                } catch (Throwable throwable) {
                    module.debug("Dynamic article following request diagnostics failed: "
                            + throwable.getClass().getName());
                }
            }
            return withFollowingFeedScope(
                    "following DynamicMossKtxKt.suspendDynAll",
                    true, hookChain::proceed);
        });
    }

    private void installFollowingFeedLoadScope() throws Throwable {
        Class<?> modelClass = module.load(classLoader,
                "com.bilibili.bplus.followinglist.home.synthesis.model."
                        + "SynthesisTabLoadModel");
        Class<?> continuationClass = module.load(classLoader, "kotlin.coroutines.c");
        Method loadRemoteData = module.declaredMethod(
                modelClass, "u", boolean.class, int.class, continuationClass);

        module.addHook("Dynamic article following page load", loadRemoteData,
                hookChain -> withFollowingFeedScope(
                        "following SynthesisTabLoadModel.loadRemoteData",
                        true, hookChain::proceed));
    }

    private Object withFollowingFeedScope(
            String source, boolean logFailure, ThrowingSupplier action)
            throws Throwable {
        module.ensureFeatureSettings(currentApplication());
        if (!module.isDynamicArticleFixEnabled()) {
            return action.get();
        }
        try {
            return HookApi.withScope(requestScope, source, action);
        } catch (Throwable throwable) {
            if (logFailure && module.isVerboseLoggingEnabled()) {
                try {
                    logFollowingFailure(source, throwable);
                } catch (Throwable ignored) {
                    // Diagnostics must never replace the original host exception.
                }
            }
            throw throwable;
        }
    }

    private void installMossIdentityHooks() throws Throwable {
        DynamicArticleRequestIdentity identity =
                new DynamicArticleRequestIdentity(module, classLoader);
        registerIdentityRewriter(
                "Dynamic article Moss metadata", MossHookHub.Factory.METADATA,
                identity::rewriteMetadata);
        registerIdentityRewriter(
                "Dynamic article Moss device", MossHookHub.Factory.DEVICE,
                identity::rewriteDevice);
        registerIdentityRewriter(
                "Dynamic article Moss Fawkes", MossHookHub.Factory.FAWKES,
                identity::preserveFawkes);

        mossHub.addUnaryCallScope(new MossHookHub.UnaryCallScope() {
            @Override
            public boolean matches(String fullMethodName) {
                return isDynamicReadRpc(fullMethodName);
            }

            @Override
            public Object around(String fullMethodName, XposedInterface.Chain chain,
                    Object[] args, MossHookHub.Next next) throws Throwable {
                module.ensureFeatureSettings(currentApplication());
                if (!module.isDynamicArticleFixEnabled()) {
                    return next.proceed(args);
                }
                String source = "Moss " + fullMethodName;
                logTargetRequest(source);
                return HookApi.withScope(requestScope, source, () -> next.proceed(args));
            }
        });
        registerDynamicGrpcTransportScope();
        module.installGroup("gRPC final header rewrite",
                () -> registerMossGrpcHeaderRewrites(identity));
        registerMossOkHttpScope();
    }

    /** Carries the dynamic-service scope from call creation to the transport thread. */
    private void registerDynamicGrpcTransportScope() {
        mossHub.addGrpcCallObserver(MossHookHub.PART_IDENTITY, new MossHookHub.GrpcCallObserver() {
            @Override
            public boolean matches(String fullMethodName) {
                return isDynamicReadRpc(fullMethodName);
            }

            @Override
            public void onCallCreated(String part, String fullMethodName, Object call) {
                module.ensureFeatureSettings(currentApplication());
                if (module.isDynamicArticleFixEnabled()) {
                    dynamicCallScopes.put(call, "Dynamic-gRPC " + fullMethodName);
                }
            }

            @Override
            public Object claimStart(String part, Object call) {
                return dynamicCallScopes.remove(call);
            }

            @Override
            public Object aroundStart(String part, Object token, XposedInterface.Chain chain,
                    Object[] args, MossHookHub.Next next) throws Throwable {
                module.ensureFeatureSettings(currentApplication());
                if (!module.isDynamicArticleFixEnabled()) {
                    return next.proceed(args);
                }
                return HookApi.withScope(requestScope, (String) token, () -> next.proceed(args));
            }
        });
    }

    private void registerMossGrpcHeaderRewrites(
            DynamicArticleRequestIdentity identity) throws Throwable {
        Class<?> headersClass = module.load(classLoader, "io.grpc.n0");
        Class<?> headerKeyClass = module.load(classLoader, "io.grpc.n0$h");
        Method headerGet = module.declaredMethod(headersClass, "g", headerKeyClass);
        Method headerDiscard = module.declaredMethod(headersClass, "e", headerKeyClass);
        Method headerPut = module.declaredMethod(
                headersClass, "o", headerKeyClass, Object.class);
        HeaderAccess access = new HeaderAccess(headerGet, headerDiscard, headerPut);

        registerMossGrpcHeaderRewrite(
                MossHookHub.PART_IDENTITY, "of1.a", access,
                new HeaderRewrite("a", "x-bili-metadata-bin", identity::rewriteMetadata),
                new HeaderRewrite("c", "x-bili-device-bin", identity::rewriteDevice));
        registerMossGrpcHeaderRewrite(
                MossHookHub.PART_FAWKES, "rf1.a", access,
                new HeaderRewrite("a", "x-bili-fawkes-req-bin", identity::preserveFawkes));
    }

    private void registerMossGrpcHeaderRewrite(
            String part,
            String interceptorClassName,
            HeaderAccess access,
            HeaderRewrite... rewrites) throws Throwable {
        Class<?> interceptorClass = module.load(classLoader, interceptorClassName);
        for (HeaderRewrite rewrite : rewrites) {
            rewrite.keyField = module.declaredField(
                    interceptorClass, rewrite.keyFieldName);
        }

        mossHub.addHeaderPopulateListener(part, (hookPart, interceptor, headers) -> {
            String source = requestScope.get();
            if (source == null || !module.isDynamicArticleFixEnabled()) {
                return;
            }
            for (HeaderRewrite rewrite : rewrites) {
                try {
                    rewriteTransportHeader(
                            headers, interceptor, rewrite, access, source);
                } catch (Throwable throwable) {
                    module.error("Dynamic article transport header rewrite failed: "
                            + "header=" + rewrite.headerName
                            + " source=" + source, throwable);
                }
            }
        });
    }

    private void rewriteTransportHeader(
            Object headers,
            Object interceptor,
            HeaderRewrite rewrite,
            HeaderAccess access,
            String source) throws Throwable {
        Object key = rewrite.keyField.get(interceptor);
        if (key == null) {
            return;
        }
        Object current = module.invoke(access.get, headers, key);
        if (!(current instanceof byte[])) {
            return;
        }
        DynamicArticleRequestIdentity.RewriteResult rewritten =
                rewrite.rewriter.rewrite((byte[]) current);
        if (rewritten.changed) {
            if (HookApi.shouldSample(transportRepairLogCount.incrementAndGet(), 10, 100)) {
                module.warn("Dynamic article transport header repaired: header="
                        + rewrite.headerName + " source=" + source
                        + " oldIdentity=" + rewritten.originalIdentity
                        + " newIdentity=" + rewritten.rewrittenIdentity);
            }
            module.invoke(access.discard, headers, key);
            module.invoke(access.put, headers, key, rewritten.bytes);
            return;
        }
        if (module.isVerboseLoggingEnabled()
                && HookApi.shouldSample(transportIdentityLogCount.incrementAndGet(), 20, 100)) {
            module.debug("Dynamic article transport header preserved: header="
                    + rewrite.headerName + " source=" + source
                    + " identity=" + rewritten.rewrittenIdentity);
        }
    }

    private void registerIdentityRewriter(
            String label, MossHookHub.Factory factory, IdentityRewriter rewriter) {
        mossHub.addFactoryRewriter(factory, bytes -> {
            String source = requestScope.get();
            if (source == null || !module.isDynamicArticleFixEnabled()) {
                return bytes;
            }
            try {
                DynamicArticleRequestIdentity.RewriteResult rewritten = rewriter.rewrite(bytes);
                if (module.isVerboseLoggingEnabled()) {
                    int sequence = identityLogCount.incrementAndGet();
                    if (HookApi.shouldSample(sequence, 20, 100)) {
                        module.debug(label
                                + (rewritten.changed ? " rewritten" : " preserved")
                                + ": source=" + source
                                + " oldIdentity=" + rewritten.originalIdentity
                                + " newIdentity=" + rewritten.rewrittenIdentity
                                + " bytes=" + rewritten.bytes.length);
                    }
                }
                return rewritten.bytes;
            } catch (Throwable throwable) {
                module.error(label + " rewrite failed; original bytes retained: source="
                        + source, throwable);
                return bytes;
            }
        });
    }

    private void registerMossOkHttpScope() {
        mossHub.addOkHttpScope(MossHookHub.PART_IDENTITY, new MossHookHub.OkHttpScope() {
            @Override
            public boolean matches(String url) {
                return isDynamicReadRpc(url);
            }

            @Override
            public Object around(String part, String url, XposedInterface.Chain chain,
                    Object[] args, MossHookHub.Next next) throws Throwable {
                module.ensureFeatureSettings(currentApplication());
                if (!module.isDynamicArticleFixEnabled()) {
                    return next.proceed(args);
                }
                Uri uri = Uri.parse(url);
                String source = "Moss-OkHttp " + uri.getEncodedPath();
                logTargetRequest(source);
                return HookApi.withScope(requestScope, source, () -> next.proceed(args));
            }
        });
    }

    private void logTargetRequest(String source) {
        if (!module.isVerboseLoggingEnabled()) {
            return;
        }
        int sequence = requestLogCount.incrementAndGet();
        if (HookApi.shouldSample(sequence, 20, 100)) {
            module.debug("Dynamic article compatible identity enabled: source=" + source
                    + " targetVersion="
                    + DynamicArticleRequestIdentity.targetVersion()
                    + " fawkes=" + FAWKES_POLICY
                    + " sample=" + sequence);
        }
    }

    private void logFollowingRequest(
            Object request,
            Method getPage,
            Method getRefreshTypeValue,
            Method getOffset,
            Method getUpdateBaseline) throws Throwable {
        int sequence = followingRequestLogCount.incrementAndGet();
        if (!HookApi.shouldSample(sequence, 20, 100)) {
            return;
        }
        module.debug("Dynamic article following request: page="
                + module.invoke(getPage, request)
                + " refreshType=" + module.invoke(getRefreshTypeValue, request)
                + " offsetLength=" + stringLength(module.invoke(getOffset, request))
                + " updateBaselineLength="
                + stringLength(module.invoke(getUpdateBaseline, request))
                + " targetVersion="
                + DynamicArticleRequestIdentity.targetVersion()
                + " fawkes=" + FAWKES_POLICY
                + " sample=" + sequence);
    }

    private void logFollowingFailure(String source, Throwable throwable) {
        int sequence = followingFailureLogCount.incrementAndGet();
        if (!HookApi.shouldSample(sequence, 20, 100)) {
            return;
        }
        module.debug("Dynamic article following request failed: source=" + source
                + " throwable=" + describeThrowableChain(throwable)
                + " targetVersion="
                + DynamicArticleRequestIdentity.targetVersion()
                + " fawkes=" + FAWKES_POLICY
                + " sample=" + sequence);
    }

    private String describeThrowableChain(Throwable throwable) {
        StringBuilder description = new StringBuilder();
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth < 4) {
            if (depth > 0) {
                description.append(" <- ");
            }
            description.append(current.getClass().getName());
            appendBusinessDetails(description, current);
            String message = current.getMessage();
            if (message != null && !message.isEmpty()) {
                description.append(" message=").append(limit(message, 240));
            }
            Throwable next = current.getCause();
            if (next == current) {
                break;
            }
            current = next;
            depth++;
        }
        return description.toString();
    }

    private void appendBusinessDetails(StringBuilder description, Throwable throwable) {
        if (!"com.bilibili.lib.moss.api.BusinessException"
                .equals(throwable.getClass().getName())) {
            return;
        }
        try {
            Method getCode = module.publicMethod(throwable.getClass(), "getCode");
            Method getReason = module.publicMethod(throwable.getClass(), "getReason");
            description.append(" code=").append(module.invoke(getCode, throwable));
            Object reason = module.invoke(getReason, throwable);
            if (reason != null && !String.valueOf(reason).isEmpty()) {
                description.append(" reason=").append(limit(String.valueOf(reason), 160));
            }
        } catch (Throwable inspectionError) {
            description.append(" businessDetailsUnavailable=")
                    .append(inspectionError.getClass().getSimpleName());
        }
    }

    private static int stringLength(Object value) {
        return value == null ? -1 : String.valueOf(value).length();
    }

    private static String limit(String value, int maxLength) {
        String singleLine = value.replace('\n', ' ').replace('\r', ' ');
        return singleLine.length() <= maxLength
                ? singleLine : singleLine.substring(0, maxLength) + "...";
    }

    private static boolean isDynamicReadRpc(String value) {
        if (value == null) {
            return false;
        }
        int serviceIndex = value.indexOf(DYNAMIC_SERVICE);
        if (serviceIndex < 0) {
            return false;
        }
        int methodStart = serviceIndex + DYNAMIC_SERVICE.length();
        int methodEnd = methodStart;
        while (methodEnd < value.length()) {
            char current = value.charAt(methodEnd);
            if (current == '?' || current == '#' || current == '/') {
                break;
            }
            methodEnd++;
        }
        return DYNAMIC_READ_METHODS.contains(value.substring(methodStart, methodEnd));
    }

    private Context currentApplication() {
        return HostApplication.get();
    }

    private static Set<String> immutableSet(String... values) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }

    private static final class HeaderAccess {
        private final Method get;
        private final Method discard;
        private final Method put;

        private HeaderAccess(Method get, Method discard, Method put) {
            this.get = get;
            this.discard = discard;
            this.put = put;
        }
    }

    private static final class HeaderRewrite {
        private final String keyFieldName;
        private final String headerName;
        private final IdentityRewriter rewriter;
        private Field keyField;

        private HeaderRewrite(
                String keyFieldName, String headerName, IdentityRewriter rewriter) {
            this.keyFieldName = keyFieldName;
            this.headerName = headerName;
            this.rewriter = rewriter;
        }
    }

    @FunctionalInterface
    private interface IdentityRewriter {
        DynamicArticleRequestIdentity.RewriteResult rewrite(byte[] source) throws Throwable;
    }

}

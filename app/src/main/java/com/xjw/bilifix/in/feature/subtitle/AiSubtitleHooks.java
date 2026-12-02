package com.xjw.bilifix.in.feature.subtitle;

import android.content.Context;
import android.net.Uri;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.HostApplication;
import com.xjw.bilifix.in.core.MossHookHub;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;

/** Enables the host's existing AI subtitle UI by requesting DmView with a supported identity. */
public final class AiSubtitleHooks {
    private static final String DM_VIEW_METHOD =
            "bilibili.community.service.dm.v1.DM/DmView";

    private final HookApi module;
    private final ClassLoader classLoader;
    private final MossHookHub mossHub;
    private final ThreadLocal<String> requestScope = new ThreadLocal<>();
    private final AtomicInteger requestLogCount = new AtomicInteger();
    private final AtomicInteger identityLogCount = new AtomicInteger();
    public AiSubtitleHooks(HookApi module, ClassLoader classLoader, MossHookHub mossHub) {
        this.module = module;
        this.classLoader = classLoader;
        this.mossHub = mossHub;
    }

    public void install() {
        module.installGroup("DmView compatible request identity", this::installMossIdentityHooks);
        module.installGroup("DmView recovered track labels", this::installTrackLabels);
        module.installGroup("AI subtitle file compatibility",
                () -> new SubtitleFileCompat(module, classLoader).install());
    }

    private void installMossIdentityHooks() throws Throwable {
        SubtitleRequestIdentity identity = new SubtitleRequestIdentity(module, classLoader);
        registerIdentityRewriter(
                "AI subtitle Moss metadata", MossHookHub.Factory.METADATA,
                identity::rewriteMetadata);
        registerIdentityRewriter(
                "AI subtitle Moss device", MossHookHub.Factory.DEVICE,
                identity::rewriteDevice);
        registerIdentityRewriter(
                "AI subtitle Moss Fawkes", MossHookHub.Factory.FAWKES,
                identity::preserveFawkes);

        DmViewRequestInspector requestInspector = new DmViewRequestInspector(module, classLoader);
        mossHub.addUnaryCallScope(new MossHookHub.UnaryCallScope() {
            @Override
            public boolean matches(String fullMethodName) {
                return isDmView(fullMethodName);
            }

            @Override
            public Object around(String fullMethodName, XposedInterface.Chain chain,
                    Object[] args, MossHookHub.Next next) throws Throwable {
                module.ensureFeatureSettings(currentApplication());
                if (!module.isAiSubtitleEnabled()) {
                    return next.proceed(args);
                }
                String source = "Moss " + fullMethodName;
                logRequest(source, requestInspector.summarize(chain.getArg(1)));
                return HookApi.withScope(requestScope, source, () -> next.proceed(args));
            }
        });
        registerMossOkHttpScope();
    }

    private void installTrackLabels() throws Throwable {
        Class<?> replyClass = module.load(classLoader,
                "com.bapis.bilibili.community.service.dm.v1.DmViewReply");
        Class<?> videoSubtitleClass = module.load(classLoader,
                "com.bapis.bilibili.community.service.dm.v1.VideoSubtitle");
        Class<?> subtitleItemClass = module.load(classLoader,
                "com.bapis.bilibili.community.service.dm.v1.SubtitleItem");
        Method getSubtitle = module.publicMethod(replyClass, "getSubtitle");
        RecoveredSubtitleLabeler labeler = new RecoveredSubtitleLabeler(
                module, videoSubtitleClass, subtitleItemClass);

        module.addHook("AI subtitle DmView response", getSubtitle, hookChain -> {
            Object result = hookChain.proceed();
            if (!module.isAiSubtitleEnabled()) {
                return result;
            }
            try {
                return labeler.labelRecoveredTracks(result);
            } catch (Throwable throwable) {
                module.error("AI subtitle recovered-track label failed", throwable);
                return result;
            }
        });
    }

    private void registerIdentityRewriter(
            String label, MossHookHub.Factory factory, IdentityRewriter rewriter) {
        mossHub.addFactoryRewriter(factory, bytes -> {
            String source = requestScope.get();
            if (source == null || !module.isAiSubtitleEnabled()) {
                return bytes;
            }
            try {
                SubtitleRequestIdentity.RewriteResult rewritten = rewriter.rewrite(bytes);
                int sequence = identityLogCount.incrementAndGet();
                if (HookApi.shouldSample(sequence, 20, 100)) {
                    module.debug(label + " rewritten: source=" + source
                            + " oldIdentity=" + rewritten.originalIdentity
                            + " newIdentity=" + rewritten.rewrittenIdentity
                            + " bytes=" + rewritten.bytes.length);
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
                return isDmView(url);
            }

            @Override
            public Object around(String part, String url, XposedInterface.Chain chain,
                    Object[] args, MossHookHub.Next next) throws Throwable {
                module.ensureFeatureSettings(currentApplication());
                if (!module.isAiSubtitleEnabled()) {
                    return next.proceed(args);
                }
                Uri uri = Uri.parse(url);
                String source = "Moss-OkHttp " + uri.getEncodedPath();
                logRequest(source, "network-dispatch");
                return HookApi.withScope(requestScope, source, () -> next.proceed(args));
            }
        });
    }

    private void logRequest(String source, String request) {
        int sequence = requestLogCount.incrementAndGet();
        if (HookApi.shouldSample(sequence, 20, 100)) {
            module.info("AI subtitle compatible identity enabled: source=" + source
                    + " targetVersion=" + SubtitleRequestIdentity.targetVersion()
                    + " request=" + request
                    + " sample=" + sequence);
        }
    }

    private static boolean isDmView(String value) {
        return value != null && value.contains(DM_VIEW_METHOD);
    }

    private Context currentApplication() {
        return HostApplication.get();
    }

    private static final class DmViewRequestInspector {
        private final HookApi module;
        private final Class<?> requestClass;
        private final Method getPid;
        private final Method getOid;
        private final Method getType;
        private final Method getIsHardBoot;
        private final Method getSpmid;

        private DmViewRequestInspector(HookApi module, ClassLoader classLoader)
                throws Throwable {
            this.module = module;
            requestClass = module.load(classLoader,
                    "com.bapis.bilibili.community.service.dm.v1.DmViewReq");
            getPid = module.publicMethod(requestClass, "getPid");
            getOid = module.publicMethod(requestClass, "getOid");
            getType = module.publicMethod(requestClass, "getType");
            getIsHardBoot = module.publicMethod(requestClass, "getIsHardBoot");
            getSpmid = module.publicMethod(requestClass, "getSpmid");
        }

        private String summarize(Object request) throws Throwable {
            if (request == null || !requestClass.isInstance(request)) {
                return request == null ? "null" : request.getClass().getName();
            }
            return "pid=" + module.invoke(getPid, request)
                    + ",oid=" + module.invoke(getOid, request)
                    + ",type=" + module.invoke(getType, request)
                    + ",hardBoot=" + module.invoke(getIsHardBoot, request)
                    + ",spmid=" + module.invoke(getSpmid, request);
        }
    }

    @FunctionalInterface
    private interface IdentityRewriter {
        SubtitleRequestIdentity.RewriteResult rewrite(byte[] source) throws Throwable;
    }

}

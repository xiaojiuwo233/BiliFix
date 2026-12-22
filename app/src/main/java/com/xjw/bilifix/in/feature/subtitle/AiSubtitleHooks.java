package com.xjw.bilifix.in.feature.subtitle;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.MossHookHub;
import com.xjw.bilifix.in.core.MossIdentity;
import com.xjw.bilifix.in.core.Setting;

import java.lang.reflect.Method;

/** Enables the host's existing AI subtitle UI by requesting DmView with a supported identity. */
public final class AiSubtitleHooks {
    private static final String DM_VIEW = "bilibili.community.service.dm.v1.DM/DmView";

    private final HookApi module;
    private final ClassLoader classLoader;
    private final MossHookHub mossHub;

    public AiSubtitleHooks(HookApi module, ClassLoader classLoader, MossHookHub mossHub) {
        this.module = module;
        this.classLoader = classLoader;
        this.mossHub = mossHub;
    }

    public void install() {
        mossHub.addOutgoingHeaderRewriter(Setting.AI_SUBTITLE,
                DM_VIEW::equals, MossIdentity::useModernVersion);
        module.installGroup("DmView recovered track labels", this::installTrackLabels);
        module.installGroup("AI subtitle file compatibility",
                () -> new SubtitleFileCompat(module, classLoader).install());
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
            if (!module.isOn(Setting.AI_SUBTITLE)) {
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
}

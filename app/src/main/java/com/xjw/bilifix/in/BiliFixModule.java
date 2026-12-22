package com.xjw.bilifix.in;

import static com.xjw.bilifix.in.core.ModuleConstants.TARGET_PACKAGE;
import static com.xjw.bilifix.in.core.ModuleConstants.WEB_PROCESS;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.HostApplication;
import com.xjw.bilifix.in.core.HostVersion;
import com.xjw.bilifix.in.core.IjkOptionHub;
import com.xjw.bilifix.in.core.MossHookHub;
import com.xjw.bilifix.in.core.RestHookHub;
import com.xjw.bilifix.in.core.Setting;
import com.xjw.bilifix.in.feature.article.ArticleHooks;
import com.xjw.bilifix.in.feature.article.DynamicArticleIdentityHooks;
import com.xjw.bilifix.in.feature.comment.FoldedCommentHooks;
import com.xjw.bilifix.in.feature.commenttranslation.CommentTranslationHooks;
import com.xjw.bilifix.in.feature.compat.CompatFeatureHooks;
import com.xjw.bilifix.in.feature.emoticon.PaidEmoticonHooks;
import com.xjw.bilifix.in.feature.feed.DomesticFeedHooks;
import com.xjw.bilifix.in.feature.location.IpLocationHooks;
import com.xjw.bilifix.in.feature.message.OfficialMessageHooks;
import com.xjw.bilifix.in.feature.player.AudioVideoSyncHooks;
import com.xjw.bilifix.in.feature.player.PlaybackRouteHooks;
import com.xjw.bilifix.in.feature.player.StoryAccurateSeekHooks;
import com.xjw.bilifix.in.feature.player.StoryPlaybackRecoveryHooks;
import com.xjw.bilifix.in.feature.share.SystemShareHooks;
import com.xjw.bilifix.in.feature.settings.SettingsManager;
import com.xjw.bilifix.in.feature.subtitle.AiSubtitleHooks;
import com.xjw.bilifix.in.feature.webview.WebViewThemeHooks;

public final class BiliFixModule extends XposedModule implements HookApi {
    private static final String TAG = "BiliFix.In";
    private final AtomicBoolean hooksInstalled = new AtomicBoolean(false);
    private final SettingsManager settingsManager =
            new SettingsManager(this, () -> installEnabledFeatures("settings-change"));
    private final List<XposedInterface.HookHandle> hookHandles = new ArrayList<>();
    private final List<Feature> pendingFeatures = new ArrayList<>();
    private SystemShareHooks systemShareHooks;
    private IpLocationHooks ipLocationHooks;
    private volatile HostVersion hostVersion;
    private volatile ClassLoader hostClassLoader;
    private volatile MossHookHub mossHub;
    private volatile RestHookHub restHub;
    private volatile IjkOptionHub ijkOptionHub;

    private volatile String processName = "unknown";

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        info("module loaded: version=" + BuildConfig.VERSION_NAME
                + " versionCode=" + BuildConfig.VERSION_CODE
                + " process=" + processName
                + " framework=" + getFrameworkName()
                + " frameworkVersion=" + getFrameworkVersion()
                + " api=" + getApiVersion());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!TARGET_PACKAGE.equals(param.getPackageName())) {
            return;
        }
        boolean mainProcess = TARGET_PACKAGE.equals(processName);
        boolean webProcess = WEB_PROCESS.equals(processName);
        if (!mainProcess && !webProcess) {
            info("skip secondary process: " + processName);
            return;
        }
        if (!hooksInstalled.compareAndSet(false, true)) {
            debug("hooks already installed: process=" + processName);
            return;
        }

        ClassLoader classLoader = param.getClassLoader();
        hostVersion = HostVersion.detect(classLoader);
        info("target package ready: process=" + processName
                + " role=" + (mainProcess ? "main" : "column-web")
                + " classLoader=" + classLoader
                + " host=" + hostVersion);

        if (hostVersion.isIncompatible()) {
            if (mainProcess) {
                settingsManager.installUiHooks(classLoader);
                info("incompatible host: only BiliFix compatibility entry installed");
            } else {
                info("incompatible host web process skipped: " + hostVersion);
            }
            return;
        }

        settingsManager.preload(param.getApplicationInfo());
        installApplicationHook(classLoader);
        hostClassLoader = classLoader;
        mossHub = new MossHookHub(this, classLoader);
        restHub = new RestHookHub(this, classLoader);
        ijkOptionHub = new IjkOptionHub(this, classLoader);
        registerFeatures(mainProcess);
        if (mainProcess) {
            settingsManager.installUiHooks(classLoader);
        }
        installEnabledFeatures("package-ready");

        info("hook installation finished: installed=" + hookHandles.size());
    }

    private void registerFeatures(boolean mainProcess) {
        ClassLoader classLoader = hostClassLoader;
        MossHookHub moss = mossHub;
        RestHookHub rest = restHub;
        IjkOptionHub ijkOptions = ijkOptionHub;
        feature("WebView theme",
                () -> new WebViewThemeHooks(this, classLoader).install(),
                Setting.RELATION_FIX, Setting.WALLET_FIX);
        feature("compat fixes",
                () -> new CompatFeatureHooks(this, classLoader, rest).install(),
                Setting.REGION_FIX, Setting.RELATION_FIX, Setting.WALLET_FIX);
        feature("paid emoticon",
                () -> new PaidEmoticonHooks(this, classLoader, rest).install(),
                Setting.PAID_EMOTICON_FIX);
        feature("comment IP location",
                () -> ipLocationHooks().installComment(),
                Setting.COMMENT_IP_LOCATION);
        if (!mainProcess) {
            feature("article",
                    () -> new ArticleHooks(this, classLoader).install(),
                    Setting.ARTICLE_FIX);
            return;
        }
        feature("audio/video sync",
                () -> new AudioVideoSyncHooks(this, ijkOptions).install(),
                Setting.AUDIO_VIDEO_SYNC);
        feature("Story playback recovery",
                () -> new StoryPlaybackRecoveryHooks(this, classLoader).install(),
                Setting.STORY_PLAYBACK_RECOVERY);
        feature("playback route switch",
                () -> new PlaybackRouteHooks(this, classLoader).install(),
                Setting.PLAYBACK_ROUTE_SWITCH);
        feature("Story accurate seek",
                () -> new StoryAccurateSeekHooks(this, classLoader, ijkOptions).install(),
                Setting.STORY_ACCURATE_SEEK);
        feature("profile",
                () -> ipLocationHooks().installProfile(),
                Setting.PROFILE_IP_LOCATION, Setting.SPACE_DOMESTIC_MODULES);
        feature("dynamic article",
                () -> new DynamicArticleIdentityHooks(this, classLoader, moss).install(),
                Setting.DYNAMIC_ARTICLE_FIX);
        feature("comment translation",
                () -> new CommentTranslationHooks(this, classLoader).install(),
                Setting.AI_COMMENT_TRANSLATION);
        feature("folded comments",
                () -> new FoldedCommentHooks(this, classLoader, moss).install(),
                Setting.FOLDED_COMMENTS);
        feature("domestic feed",
                () -> new DomesticFeedHooks(this, classLoader, rest).install(),
                Setting.DOMESTIC_FEED);
        feature("official messages",
                () -> new OfficialMessageHooks(this, classLoader, moss).install(),
                Setting.OFFICIAL_MESSAGE_FIX);
        feature("AI subtitle",
                () -> new AiSubtitleHooks(this, classLoader, moss).install(),
                Setting.AI_SUBTITLE);
        feature("system share", () -> {
            systemShareHooks = new SystemShareHooks(this, classLoader);
            systemShareHooks.install();
            if (HostApplication.get() != null) {
                systemShareHooks.installDeferredCommentHooks();
            }
        }, Setting.SYSTEM_SHARE);
    }

    /** Registers hooks to install once any of the given switches is on. */
    private void feature(String name, ThrowingAction installer, Setting... settings) {
        pendingFeatures.add(new Feature(name, installer, settings));
    }

    private void installEnabledFeatures(String reason) {
        int hooksBefore = hookHandles.size();
        int installed = 0;
        for (Iterator<Feature> iterator = pendingFeatures.iterator(); iterator.hasNext(); ) {
            Feature feature = iterator.next();
            if (isAnyOn(feature.settings())) {
                iterator.remove();
                installed++;
                installGroup(feature.name(), feature.installer());
            }
        }
        if (installed == 0) {
            return;
        }
        mossHub.install();
        restHub.install();
        ijkOptionHub.install();
        info("features installed: reason=" + reason + " features=" + installed
                + " hooksAdded=" + (hookHandles.size() - hooksBefore)
                + " hooksTotal=" + hookHandles.size());
    }

    private boolean isAnyOn(Setting... settings) {
        for (Setting setting : settings) {
            if (settingsManager.isOn(setting)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The profile and comment features share one instance (request scope, REST hooks).
     * Only reached from feature installers, which run on the main thread.
     */
    private IpLocationHooks ipLocationHooks() {
        if (ipLocationHooks == null) {
            ipLocationHooks = new IpLocationHooks(this, hostClassLoader, mossHub, restHub);
        }
        return ipLocationHooks;
    }

    private record Feature(String name, ThrowingAction installer, Setting... settings) {
    }

    private void installApplicationHook(ClassLoader classLoader) {
        installGroup("application start", () -> addHook("BiliApplication.onCreate",
                declaredMethod(load(classLoader, "tv.danmaku.bili.l"), "onCreate"), chain -> {
                    Object result = chain.proceed();
                    settingsManager.attach((Context) chain.getThisObject());
                    if (systemShareHooks != null) {
                        systemShareHooks.installDeferredCommentHooks();
                    }
                    return result;
                }));
    }

    @Override
    public HostVersion hostVersion() {
        HostVersion value = hostVersion;
        if (value == null) {
            throw new IllegalStateException("host version requested before package ready");
        }
        return value;
    }

    @Override
    public boolean isOn(Setting setting) {
        return settingsManager.isOn(setting);
    }

    @Override
    public boolean deoptimizeFeatureMethod(Method method) {
        return deoptimize(method);
    }

    @Override
    public Class<?> load(ClassLoader classLoader, String name) throws ClassNotFoundException {
        Class<?> result = Class.forName(name, false, classLoader);
        if (isVerboseLoggingEnabled()) {
            debug("resolved class: " + name + " -> " + result);
        }
        return result;
    }

    @Override
    public Method declaredMethod(Class<?> owner, String name, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        Method method = owner.getDeclaredMethod(name, parameterTypes);
        method.setAccessible(true);
        if (isVerboseLoggingEnabled()) {
            debug("resolved method: " + method);
        }
        return method;
    }

    @Override
    public Method publicMethod(Class<?> owner, String name, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        Method method = owner.getMethod(name, parameterTypes);
        method.setAccessible(true);
        if (isVerboseLoggingEnabled()) {
            debug("resolved public method: " + method);
        }
        return method;
    }

    @Override
    public Field declaredField(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        if (isVerboseLoggingEnabled()) {
            debug("resolved field: " + field);
        }
        return field;
    }

    @Override
    public Object invoke(Method method, Object receiver, Object... args) throws Throwable {
        try {
            return method.invoke(receiver, args);
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause();
            throw cause == null ? exception : cause;
        }
    }

    @Override
    public void addHook(String label, Method method, XposedInterface.Hooker hooker) {
        XposedInterface.HookHandle handle = hook(method)
                .setPriority(XposedInterface.PRIORITY_HIGHEST)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(hooker);
        hookHandles.add(handle);
        info("hook installed: " + label + " -> " + method);
    }

    @Override
    public void debug(String message) {
        writeLog(Log.DEBUG, message, null);
    }

    @Override
    public void info(String message) {
        writeLog(Log.INFO, message, null);
    }

    @Override
    public void warn(String message) {
        writeLog(Log.WARN, message, null);
    }

    @Override
    public void error(String message, Throwable throwable) {
        writeLog(Log.ERROR, message, throwable);
    }

    private void writeLog(int priority, String message, Throwable throwable) {
        if (priority == Log.DEBUG && !isVerboseLoggingEnabled()) {
            return;
        }
        String processMessage = "[" + processName + "] " + message;
        try {
            log(priority, TAG, processMessage, throwable);
            return;
        } catch (Throwable ignored) {
            // Android logcat remains available if framework logging is unavailable.
        }
        if (throwable == null) {
            Log.println(priority, TAG, processMessage);
        } else {
            Log.println(priority, TAG,
                    processMessage + "\n" + Log.getStackTraceString(throwable));
        }
    }

}

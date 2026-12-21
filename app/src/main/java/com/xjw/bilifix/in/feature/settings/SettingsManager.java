package com.xjw.bilifix.in.feature.settings;

import static com.xjw.bilifix.in.core.ModuleConstants.TARGET_PACKAGE;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.util.Xml;

import com.xjw.bilifix.in.core.HookApi;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Owns BiliFix setting state, persistence and cross-process broadcast synchronization. */
public final class SettingsManager {
    private static final boolean DEFAULT_FEATURE_ENABLED = false;
    private static final String SETTINGS_FILE = "bilifix_in_settings";
    private static final String SETTINGS_CHANGED_ACTION =
            TARGET_PACKAGE + ".BILIFIX_SETTINGS_CHANGED";

    static final String KEY_ARTICLE_FIX_ENABLED =
            "bilifix_article_fix_enabled";
    static final String KEY_DYNAMIC_ARTICLE_FIX_ENABLED =
            "bilifix_dynamic_article_fix_enabled";
    static final String KEY_IMAGE_PREVIEW_ENABLED =
            "bilifix_image_preview_enabled";
    static final String KEY_REGION_FIX_ENABLED =
            "bilifix_region_fix_enabled";
    static final String KEY_RELATION_FIX_ENABLED =
            "bilifix_relation_fix_enabled";
    static final String KEY_WALLET_FIX_ENABLED =
            "bilifix_wallet_fix_enabled";
    // The pre-split "show IP location" key now only drives the profile half. Reusing it
    // keeps the profile switch on for users who had the combined switch enabled, while the
    // deprecated comment half starts unchecked under its own new key.
    static final String KEY_PROFILE_IP_LOCATION_ENABLED =
            "bilifix_ip_location_enabled";
    static final String KEY_COMMENT_IP_LOCATION_ENABLED =
            "bilifix_comment_ip_location_enabled";
    static final String KEY_SPACE_DOMESTIC_MODULES_ENABLED =
            "bilifix_space_domestic_modules_enabled";
    static final String KEY_AI_SUBTITLE_ENABLED =
            "bilifix_ai_subtitle_enabled";
    static final String KEY_AI_COMMENT_TRANSLATION_ENABLED =
            "bilifix_ai_comment_translation_enabled";
    static final String KEY_PAID_EMOTICON_FIX_ENABLED =
            "bilifix_paid_emoticon_fix_enabled";
    static final String KEY_SYSTEM_SHARE_ENABLED =
            "bilifix_system_share_enabled";
    static final String KEY_AUDIO_VIDEO_SYNC_ENABLED =
            "bilifix_audio_video_sync_enabled";
    static final String KEY_STORY_PLAYBACK_RECOVERY_ENABLED =
            "bilifix_story_playback_recovery_enabled";
    static final String KEY_PLAYBACK_ROUTE_SWITCH_ENABLED =
            "bilifix_playback_route_switch_enabled";
    static final String KEY_STORY_ACCURATE_SEEK_ENABLED =
            "bilifix_story_accurate_seek_enabled";
    static final String KEY_FOLDED_COMMENTS_ENABLED =
            "bilifix_folded_comments_enabled";
    static final String KEY_DOMESTIC_FEED_ENABLED =
            "bilifix_domestic_feed_enabled";
    static final String KEY_OFFICIAL_MESSAGE_FIX_ENABLED =
            "bilifix_official_message_fix_enabled";
    static final String KEY_VERBOSE_LOGGING_ENABLED =
            "bilifix_verbose_logging_enabled";
    static final String KEY_SETTINGS_ENTRY = "bilifix_settings_entry";
    static final String KEY_ABOUT = "bilifix_about";
    static final String KEY_CHECK_UPDATE = "bilifix_check_update";
    static final String ARG_BILIFIX_SETTINGS_PAGE = "bilifix_settings_page";

    static final String ADVANCED_SETTINGS_FRAGMENT =
            "com.bilibili.app.preferences."
                    + "PreferenceAdvancedSetting$AdvancedOtherPrefFragment";

    private final HookApi module;
    private final Object stateLock = new Object();
    private final AtomicBoolean receiverRegistered = new AtomicBoolean(false);
    private final AtomicBoolean storageLogged = new AtomicBoolean(false);

    private volatile boolean loaded;
    private volatile Snapshot state = Snapshot.defaults();
    private volatile Runnable changeListener;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !SETTINGS_CHANGED_ACTION.equals(intent.getAction())) {
                return;
            }
            apply(Snapshot.fromBroadcast(intent, state), "broadcast");
        }
    };

    public SettingsManager(HookApi module) {
        this.module = module;
    }

    public void setChangeListener(Runnable listener) {
        changeListener = listener;
    }

    /**
     * 这时还没有 Application，拿不到 Context，只能直接读设置文件，用来决定启动时装哪些功能。
     * 不要把 loaded 置上，后面有 Context 时仍以 SharedPreferences 为准再读一次。
     */
    public void preload(ApplicationInfo applicationInfo) {
        if (applicationInfo == null || applicationInfo.dataDir == null) {
            return;
        }
        File file = new File(applicationInfo.dataDir,
                "shared_prefs" + File.separator + SETTINGS_FILE + ".xml");
        if (!file.isFile()) {
            module.info("settings preload skipped: file absent, defaults assumed");
            return;
        }
        try (InputStream input = new FileInputStream(file)) {
            Snapshot snapshot = Snapshot.fromMap(parseBooleanPreferences(input));
            synchronized (stateLock) {
                if (!loaded) {
                    state = snapshot;
                }
            }
            module.info("settings preloaded from file: " + snapshot);
        } catch (Throwable throwable) {
            module.error("settings preload failed; defaults assumed until context is ready",
                    throwable);
        }
    }

    private static Map<String, Boolean> parseBooleanPreferences(InputStream input)
            throws Exception {
        Map<String, Boolean> values = new HashMap<>();
        XmlPullParser parser = Xml.newPullParser();
        parser.setInput(input, StandardCharsets.UTF_8.name());
        int event = parser.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && "boolean".equals(parser.getName())) {
                String name = parser.getAttributeValue(null, "name");
                String value = parser.getAttributeValue(null, "value");
                if (name != null && value != null) {
                    values.put(name, Boolean.parseBoolean(value));
                }
            }
            event = parser.next();
        }
        return values;
    }

    public void installUiHooks(ClassLoader classLoader) {
        if (!module.hostVersion().isIncompatible()) {
            new SettingsDeepLinkHooks(module).install(classLoader);
        }
        new SettingsUiHooks(module, this).install(classLoader);
    }

    boolean persist(Context context, String key, boolean value) {
        try {
            SharedPreferences preferences = preferences(context);
            Snapshot snapshot;
            boolean changed;
            // The write, the read-back and the publish must be atomic against ensureLoaded(),
            // which would otherwise republish the snapshot it captured before this write.
            synchronized (stateLock) {
                SharedPreferences.Editor editor = preferences.edit().putBoolean(key, value);
                if (KEY_ARTICLE_FIX_ENABLED.equals(key)) {
                    // Compatibility with 0.3.x: image preview follows the article repair switch.
                    editor.putBoolean(KEY_IMAGE_PREVIEW_ENABLED, value);
                }
                // apply() keeps the settings switch off the main thread's disk write path; the
                // in-memory state below is what every feature hook actually reads.
                editor.apply();
                snapshot = Snapshot.fromPreferences(preferences);
                changed = applyLocked(snapshot, "settings-page");
            }
            notifyChanged(changed);

            Intent update = new Intent(SETTINGS_CHANGED_ACTION).setPackage(TARGET_PACKAGE);
            snapshot.putExtras(update);
            context.sendBroadcast(update);
            module.info("setting persisted: key=" + key + " value=" + value
                    + " broadcast=true");
            return true;
        } catch (Throwable throwable) {
            module.error("setting persistence failed: key=" + key + " value=" + value,
                    throwable);
            return false;
        }
    }

    public void ensureFeatureSettings(Context context) {
        if (context == null) {
            return;
        }
        registerReceiver(context);
        ensureLoaded(context);
    }

    public void ensureLoaded(Context context) {
        if (loaded || context == null) {
            return;
        }
        boolean changed;
        synchronized (stateLock) {
            if (loaded) {
                return;
            }
            changed = applyLocked(
                    Snapshot.fromPreferences(preferences(context)), "shared-preferences");
        }
        notifyChanged(changed);
    }

    private SharedPreferences preferences(Context context) {
        Context applicationContext = context.getApplicationContext();
        Context storageContext = applicationContext != null ? applicationContext : context;
        SharedPreferences preferences = storageContext.getSharedPreferences(SETTINGS_FILE, 0);
        if (storageLogged.compareAndSet(false, true)) {
            module.info("settings storage resolved: requestContext="
                    + context.getClass().getName()
                    + " storageContext=" + storageContext.getClass().getName()
                    + " package=" + storageContext.getPackageName()
                    + " implementation=" + preferences.getClass().getName());
        }
        return preferences;
    }


    private void apply(Snapshot snapshot, String source) {
        boolean changed;
        synchronized (stateLock) {
            changed = applyLocked(snapshot, source);
        }
        notifyChanged(changed);
    }

    private boolean applyLocked(Snapshot snapshot, String source) {
        boolean changed = !loaded || !state.sameAs(snapshot);
        state = snapshot;
        loaded = true;
        if (changed) {
            module.info("settings applied: source=" + source + " " + snapshot);
        } else if (module.isVerboseLoggingEnabled()) {
            module.debug("settings unchanged: source=" + source + " " + snapshot);
        }
        return changed;
    }

    private void notifyChanged(boolean changed) {
        Runnable listener = changeListener;
        if (!changed || listener == null) {
            return;
        }
        try {
            listener.run();
        } catch (Throwable throwable) {
            module.error("settings change listener failed", throwable);
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    public void registerReceiver(Context context) {
        if (context == null || !receiverRegistered.compareAndSet(false, true)) {
            return;
        }
        Context applicationContext = context.getApplicationContext();
        if (applicationContext == null) {
            applicationContext = context;
        }
        try {
            IntentFilter filter = new IntentFilter(SETTINGS_CHANGED_ACTION);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                applicationContext.registerReceiver(
                        receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                applicationContext.registerReceiver(receiver, filter);
            }
            module.info("settings receiver registered");
        } catch (Throwable throwable) {
            receiverRegistered.set(false);
            module.error("settings receiver registration failed", throwable);
        }
    }

    public boolean isArticleFixEnabled() {
        return state.articleFix;
    }

    public boolean isDynamicArticleFixEnabled() {
        return state.dynamicArticleFix;
    }

    public boolean isImagePreviewEnabled() {
        return state.articleFix;
    }

    public boolean isRegionFixEnabled() {
        return state.regionFix;
    }

    public boolean isRelationFixEnabled() {
        return state.relationFix;
    }

    public boolean isWalletFixEnabled() {
        return state.walletFix;
    }

    public boolean isProfileIpLocationEnabled() {
        return state.profileIpLocation;
    }

    public boolean isCommentIpLocationEnabled() {
        return state.commentIpLocation;
    }

    public boolean isSpaceDomesticModulesEnabled() {
        return state.spaceDomesticModules;
    }

    public boolean isAiSubtitleEnabled() {
        return state.aiSubtitle;
    }

    public boolean isAiCommentTranslationEnabled() {
        return state.aiCommentTranslation;
    }

    public boolean isPaidEmoticonFixEnabled() {
        return state.paidEmoticonFix;
    }

    public boolean isSystemShareEnabled() {
        return state.systemShare;
    }

    public boolean isAudioVideoSyncEnabled() {
        return state.audioVideoSync;
    }

    public boolean isStoryPlaybackRecoveryEnabled() {
        return state.storyPlaybackRecovery;
    }

    public boolean isPlaybackRouteSwitchEnabled() {
        return state.playbackRouteSwitch;
    }

    public boolean isStoryAccurateSeekEnabled() {
        return state.storyAccurateSeek;
    }

    public boolean isFoldedCommentsEnabled() {
        return state.foldedComments;
    }

    public boolean isDomesticFeedEnabled() {
        return state.domesticFeed;
    }

    public boolean isOfficialMessageFixEnabled() {
        return state.officialMessageFix;
    }

    public boolean isVerboseLoggingEnabled() {
        return state.verboseLogging;
    }


    private static final class Snapshot {
        final boolean articleFix;
        final boolean dynamicArticleFix;
        final boolean regionFix;
        final boolean relationFix;
        final boolean walletFix;
        final boolean profileIpLocation;
        final boolean commentIpLocation;
        final boolean spaceDomesticModules;
        final boolean aiSubtitle;
        final boolean aiCommentTranslation;
        final boolean paidEmoticonFix;
        final boolean systemShare;
        final boolean audioVideoSync;
        final boolean storyPlaybackRecovery;
        final boolean playbackRouteSwitch;
        final boolean storyAccurateSeek;
        final boolean foldedComments;
        final boolean domesticFeed;
        final boolean officialMessageFix;
        final boolean verboseLogging;

        Snapshot(
                boolean articleFix,
                boolean dynamicArticleFix,
                boolean regionFix,
                boolean relationFix,
                boolean walletFix,
                boolean profileIpLocation,
                boolean commentIpLocation,
                boolean spaceDomesticModules,
                boolean aiSubtitle,
                boolean aiCommentTranslation,
                boolean paidEmoticonFix,
                boolean systemShare,
                boolean audioVideoSync,
                boolean storyPlaybackRecovery,
                boolean playbackRouteSwitch,
                boolean storyAccurateSeek,
                boolean foldedComments,
                boolean domesticFeed,
                boolean officialMessageFix,
                boolean verboseLogging) {
            this.articleFix = articleFix;
            this.dynamicArticleFix = dynamicArticleFix;
            this.regionFix = regionFix;
            this.relationFix = relationFix;
            this.walletFix = walletFix;
            this.profileIpLocation = profileIpLocation;
            this.commentIpLocation = commentIpLocation;
            this.spaceDomesticModules = spaceDomesticModules;
            this.aiSubtitle = aiSubtitle;
            this.aiCommentTranslation = aiCommentTranslation;
            this.paidEmoticonFix = paidEmoticonFix;
            this.systemShare = systemShare;
            this.audioVideoSync = audioVideoSync;
            this.storyPlaybackRecovery = storyPlaybackRecovery;
            this.playbackRouteSwitch = playbackRouteSwitch;
            this.storyAccurateSeek = storyAccurateSeek;
            this.foldedComments = foldedComments;
            this.domesticFeed = domesticFeed;
            this.officialMessageFix = officialMessageFix;
            this.verboseLogging = verboseLogging;
        }

        static Snapshot defaults() {
            return new Snapshot(
                    DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED,
                    DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED,
                    DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED,
                    DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED,
                    DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED,
                    DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED,
                    DEFAULT_FEATURE_ENABLED, DEFAULT_FEATURE_ENABLED);
        }

        static Snapshot fromPreferences(SharedPreferences preferences) {
            return new Snapshot(
                    preferences.getBoolean(
                            KEY_ARTICLE_FIX_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_DYNAMIC_ARTICLE_FIX_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_REGION_FIX_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_RELATION_FIX_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_WALLET_FIX_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_PROFILE_IP_LOCATION_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_COMMENT_IP_LOCATION_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_SPACE_DOMESTIC_MODULES_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_AI_SUBTITLE_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_AI_COMMENT_TRANSLATION_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_PAID_EMOTICON_FIX_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_SYSTEM_SHARE_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_AUDIO_VIDEO_SYNC_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_STORY_PLAYBACK_RECOVERY_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_PLAYBACK_ROUTE_SWITCH_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_STORY_ACCURATE_SEEK_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_FOLDED_COMMENTS_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_DOMESTIC_FEED_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_OFFICIAL_MESSAGE_FIX_ENABLED, DEFAULT_FEATURE_ENABLED),
                    preferences.getBoolean(
                            KEY_VERBOSE_LOGGING_ENABLED, DEFAULT_FEATURE_ENABLED));
        }

        static Snapshot fromMap(Map<String, Boolean> values) {
            return new Snapshot(
                    valueOf(values, KEY_ARTICLE_FIX_ENABLED),
                    valueOf(values, KEY_DYNAMIC_ARTICLE_FIX_ENABLED),
                    valueOf(values, KEY_REGION_FIX_ENABLED),
                    valueOf(values, KEY_RELATION_FIX_ENABLED),
                    valueOf(values, KEY_WALLET_FIX_ENABLED),
                    valueOf(values, KEY_PROFILE_IP_LOCATION_ENABLED),
                    valueOf(values, KEY_COMMENT_IP_LOCATION_ENABLED),
                    valueOf(values, KEY_SPACE_DOMESTIC_MODULES_ENABLED),
                    valueOf(values, KEY_AI_SUBTITLE_ENABLED),
                    valueOf(values, KEY_AI_COMMENT_TRANSLATION_ENABLED),
                    valueOf(values, KEY_PAID_EMOTICON_FIX_ENABLED),
                    valueOf(values, KEY_SYSTEM_SHARE_ENABLED),
                    valueOf(values, KEY_AUDIO_VIDEO_SYNC_ENABLED),
                    valueOf(values, KEY_STORY_PLAYBACK_RECOVERY_ENABLED),
                    valueOf(values, KEY_PLAYBACK_ROUTE_SWITCH_ENABLED),
                    valueOf(values, KEY_STORY_ACCURATE_SEEK_ENABLED),
                    valueOf(values, KEY_FOLDED_COMMENTS_ENABLED),
                    valueOf(values, KEY_DOMESTIC_FEED_ENABLED),
                    valueOf(values, KEY_OFFICIAL_MESSAGE_FIX_ENABLED),
                    valueOf(values, KEY_VERBOSE_LOGGING_ENABLED));
        }

        private static boolean valueOf(Map<String, Boolean> values, String key) {
            Boolean value = values.get(key);
            return value == null ? DEFAULT_FEATURE_ENABLED : value;
        }

        /** Values absent from the broadcast fall back to {@code fallback}, never to the default. */
        static Snapshot fromBroadcast(Intent intent, Snapshot fallback) {
            return new Snapshot(
                    intent.getBooleanExtra(
                            KEY_ARTICLE_FIX_ENABLED, fallback.articleFix),
                    intent.getBooleanExtra(
                            KEY_DYNAMIC_ARTICLE_FIX_ENABLED, fallback.dynamicArticleFix),
                    intent.getBooleanExtra(
                            KEY_REGION_FIX_ENABLED, fallback.regionFix),
                    intent.getBooleanExtra(
                            KEY_RELATION_FIX_ENABLED, fallback.relationFix),
                    intent.getBooleanExtra(
                            KEY_WALLET_FIX_ENABLED, fallback.walletFix),
                    intent.getBooleanExtra(
                            KEY_PROFILE_IP_LOCATION_ENABLED, fallback.profileIpLocation),
                    intent.getBooleanExtra(
                            KEY_COMMENT_IP_LOCATION_ENABLED, fallback.commentIpLocation),
                    intent.getBooleanExtra(
                            KEY_SPACE_DOMESTIC_MODULES_ENABLED, fallback.spaceDomesticModules),
                    intent.getBooleanExtra(
                            KEY_AI_SUBTITLE_ENABLED, fallback.aiSubtitle),
                    intent.getBooleanExtra(
                            KEY_AI_COMMENT_TRANSLATION_ENABLED, fallback.aiCommentTranslation),
                    intent.getBooleanExtra(
                            KEY_PAID_EMOTICON_FIX_ENABLED, fallback.paidEmoticonFix),
                    intent.getBooleanExtra(
                            KEY_SYSTEM_SHARE_ENABLED, fallback.systemShare),
                    intent.getBooleanExtra(
                            KEY_AUDIO_VIDEO_SYNC_ENABLED, fallback.audioVideoSync),
                    intent.getBooleanExtra(
                            KEY_STORY_PLAYBACK_RECOVERY_ENABLED, fallback.storyPlaybackRecovery),
                    intent.getBooleanExtra(
                            KEY_PLAYBACK_ROUTE_SWITCH_ENABLED, fallback.playbackRouteSwitch),
                    intent.getBooleanExtra(
                            KEY_STORY_ACCURATE_SEEK_ENABLED, fallback.storyAccurateSeek),
                    intent.getBooleanExtra(
                            KEY_FOLDED_COMMENTS_ENABLED, fallback.foldedComments),
                    intent.getBooleanExtra(
                            KEY_DOMESTIC_FEED_ENABLED, fallback.domesticFeed),
                    intent.getBooleanExtra(
                            KEY_OFFICIAL_MESSAGE_FIX_ENABLED, fallback.officialMessageFix),
                    intent.getBooleanExtra(
                            KEY_VERBOSE_LOGGING_ENABLED, fallback.verboseLogging));
        }

        void putExtras(Intent intent) {
            intent.putExtra(KEY_ARTICLE_FIX_ENABLED, articleFix)
                    .putExtra(KEY_DYNAMIC_ARTICLE_FIX_ENABLED, dynamicArticleFix)
                    // Compatibility with 0.3.x: image preview follows the article repair switch.
                    .putExtra(KEY_IMAGE_PREVIEW_ENABLED, articleFix)
                    .putExtra(KEY_REGION_FIX_ENABLED, regionFix)
                    .putExtra(KEY_RELATION_FIX_ENABLED, relationFix)
                    .putExtra(KEY_WALLET_FIX_ENABLED, walletFix)
                    .putExtra(KEY_PROFILE_IP_LOCATION_ENABLED, profileIpLocation)
                    .putExtra(KEY_COMMENT_IP_LOCATION_ENABLED, commentIpLocation)
                    .putExtra(KEY_SPACE_DOMESTIC_MODULES_ENABLED, spaceDomesticModules)
                    .putExtra(KEY_AI_SUBTITLE_ENABLED, aiSubtitle)
                    .putExtra(KEY_AI_COMMENT_TRANSLATION_ENABLED, aiCommentTranslation)
                    .putExtra(KEY_PAID_EMOTICON_FIX_ENABLED, paidEmoticonFix)
                    .putExtra(KEY_SYSTEM_SHARE_ENABLED, systemShare)
                    .putExtra(KEY_AUDIO_VIDEO_SYNC_ENABLED, audioVideoSync)
                    .putExtra(KEY_STORY_PLAYBACK_RECOVERY_ENABLED, storyPlaybackRecovery)
                    .putExtra(KEY_PLAYBACK_ROUTE_SWITCH_ENABLED, playbackRouteSwitch)
                    .putExtra(KEY_STORY_ACCURATE_SEEK_ENABLED, storyAccurateSeek)
                    .putExtra(KEY_FOLDED_COMMENTS_ENABLED, foldedComments)
                    .putExtra(KEY_DOMESTIC_FEED_ENABLED, domesticFeed)
                    .putExtra(KEY_OFFICIAL_MESSAGE_FIX_ENABLED, officialMessageFix)
                    .putExtra(KEY_VERBOSE_LOGGING_ENABLED, verboseLogging);
        }

        boolean sameAs(Snapshot other) {
            return articleFix == other.articleFix
                    && dynamicArticleFix == other.dynamicArticleFix
                    && regionFix == other.regionFix
                    && relationFix == other.relationFix
                    && walletFix == other.walletFix
                    && profileIpLocation == other.profileIpLocation
                    && commentIpLocation == other.commentIpLocation
                    && spaceDomesticModules == other.spaceDomesticModules
                    && aiSubtitle == other.aiSubtitle
                    && aiCommentTranslation == other.aiCommentTranslation
                    && paidEmoticonFix == other.paidEmoticonFix
                    && systemShare == other.systemShare
                    && audioVideoSync == other.audioVideoSync
                    && storyPlaybackRecovery == other.storyPlaybackRecovery
                    && playbackRouteSwitch == other.playbackRouteSwitch
                    && storyAccurateSeek == other.storyAccurateSeek
                    && foldedComments == other.foldedComments
                    && domesticFeed == other.domesticFeed
                    && officialMessageFix == other.officialMessageFix
                    && verboseLogging == other.verboseLogging;
        }

        @Override
        public String toString() {
            return "articleFix=" + articleFix
                    + " dynamicArticleFix=" + dynamicArticleFix
                    + " imagePreview=" + articleFix
                    + " regionFix=" + regionFix
                    + " relationFix=" + relationFix
                    + " walletFix=" + walletFix
                    + " profileIpLocation=" + profileIpLocation
                    + " commentIpLocation=" + commentIpLocation
                    + " spaceDomesticModules=" + spaceDomesticModules
                    + " aiSubtitle=" + aiSubtitle
                    + " aiCommentTranslation=" + aiCommentTranslation
                    + " paidEmoticonFix=" + paidEmoticonFix
                    + " systemShare=" + systemShare
                    + " audioVideoSync=" + audioVideoSync
                    + " storyPlaybackRecovery=" + storyPlaybackRecovery
                    + " playbackRouteSwitch=" + playbackRouteSwitch
                    + " storyAccurateSeek=" + storyAccurateSeek
                    + " foldedComments=" + foldedComments
                    + " domesticFeed=" + domesticFeed
                    + " officialMessageFix=" + officialMessageFix
                    + " verboseLogging=" + verboseLogging;
        }
    }
}

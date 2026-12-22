package com.xjw.bilifix.in.feature.player;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseArray;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.Setting;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** Recovers Story videos whose IJK items died with {@code :ijkservice}; */
public final class StoryPlaybackRecoveryHooks {
    private static final String IJK = "tv.danmaku.ijk.media.player.";
    private static final String STORY = "com.bilibili.video.story.player.";
    private static final int ERROR_SERVICE_DISCONNECTED = 10001;
    private static final int ERROR_ILLEGAL_PREPARE = 10010;
    private static final int PREPARING = 2;
    private static final int PLAYING = 4;
    private static final int PAUSED = 5;
    /** {@code PlayableCache$a} state of a failed preload, unrelated to the player states. */
    private static final int PRELOAD_FAILED = 3;
    /** A video failing again this soon after its reload is left to the host, so it cannot loop. */
    private static final long RETRY_INTERVAL_MS = 10_000L;

    private final HookApi module;
    private final ClassLoader classLoader;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    // isBinderAlive() turns false only after a failed call, so the items are remembered instead.
    private final Set<Object> disconnectedItems =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Class<?> mediaItemClass;
    private final Method mediaItemIjkItem;
    private final Field pagerForeground;
    private final Method pagerActive;
    private final Field pagerPlayer;
    private final Field playerCore;
    private final Field playerHandler;
    private final Method handlerOwnsItem;
    private final Field handlerProvider;
    private final Method providerCurrentId;
    private final Method providerReload;
    private final Field coreContext;
    private final Field coreAbsent;
    private final Field coreLostState;
    private final Method coreIsLive;
    private final Field contextAdapter;
    private final Field contextItem;
    private final Field contextLastPosition;
    // Main thread only.
    private WeakReference<Object> foregroundPager = new WeakReference<>(null);
    private String reloadedId;
    private long nextReloadAt;

    public StoryPlaybackRecoveryHooks(HookApi module, ClassLoader classLoader)
            throws ReflectiveOperationException {
        this.module = module;
        this.classLoader = classLoader;
        mediaItemClass = load("qw3.a");
        mediaItemIjkItem = module.declaredMethod(mediaItemClass, "z");
        Class<?> pager = load(STORY + "StoryPagerPlayer");
        pagerForeground = module.declaredField(pager, "H");
        pagerActive = module.declaredMethod(pager, "Z2");
        pagerPlayer = module.declaredField(pager, "e");
        Class<?> player = load(STORY + "StoryPlayer");
        playerCore = module.declaredField(player, "b");
        playerHandler = module.declaredField(player, "o");
        Class<?> handler = load(STORY + "StoryVideoPlayHandler");
        handlerOwnsItem = module.declaredMethod(handler, "l0");
        handlerProvider = module.declaredField(handler, "g");
        Class<?> provider = load(STORY + "datasource.r");
        providerCurrentId = module.declaredMethod(provider, "v");
        providerReload = module.declaredMethod(
                provider, "T", Integer.class, Long.class, load("sf3.l"));
        Class<?> core = load("tt3.p0");
        coreContext = module.declaredField(core, "b");
        coreAbsent = module.declaredField(core, "y");
        coreLostState = module.declaredField(core, "K");
        coreIsLive = module.declaredMethod(core, "B9");
        Class<?> context = load("ow3.w");
        contextAdapter = module.declaredField(context, "a");
        contextItem = module.declaredField(context, "i");
        contextLastPosition = module.declaredField(context, "g");
    }

    public void install() throws ReflectiveOperationException {
        Class<?> serviceConnection =
                load(IJK + "IjkMediaPlayer$IjkMediaPlayerServiceConnection");
        Method serviceDisconnected =
                module.declaredMethod(serviceConnection, "serviceDisconnectedHandle");
        Field registeredItems = module.declaredField(serviceConnection, "mItems");
        Class<?> cache = load(STORY + "datasource.PlayableCache");
        Class<?> cacheEntry = load(STORY + "datasource.PlayableCache$a");
        Method findEntry = module.declaredMethod(cache, "n", String.class);
        Method evictEntry = module.declaredMethod(cache, "s", cacheEntry, boolean.class);
        Method entryItem = module.declaredMethod(cacheEntry, "j");
        Method deliverEntry = module.declaredMethod(cacheEntry, "m", cacheEntry);
        Method setEntryState = module.declaredMethod(cacheEntry, "s", int.class);
        Method selectVideo = module.declaredMethod(
                load(STORY + "datasource.r"), "c0", int.class, boolean.class);
        Method pagerResumed = module.declaredMethod(load(STORY + "StoryPagerPlayer"), "r3");
        Method coreRestore = module.declaredMethod(load("tt3.p0"), "H4");
        Class<?> context = load("ow3.w");
        Method playbackError = module.declaredMethod(context, "p0",
                context, load(IJK + "IMediaPlayer"), int.class, int.class);

        module.addHook("remember disconnected IJK items", serviceDisconnected, chain -> {
            if (!module.isOn(Setting.STORY_PLAYBACK_RECOVERY)) {
                return chain.proceed();
            }
            Object connection = chain.getThisObject();
            // The host clears mItems while holding this singleton's monitor.
            synchronized (connection) {
                try {
                    SparseArray<?> items = (SparseArray<?>) registeredItems.get(connection);
                    for (int index = 0; index < items.size(); index++) {
                        Object item = ((WeakReference<?>) items.valueAt(index)).get();
                        if (item != null) {
                            disconnectedItems.add(item);
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException failure) {
                    logFailure(failure);
                }
                return chain.proceed();
            }
        });
        module.addHook("drop disconnected Story preloads", findEntry, chain -> {
            Object entry = chain.proceed();
            if (entry == null || !module.isOn(Setting.STORY_PLAYBACK_RECOVERY)
                    || disconnectedItems.isEmpty()) {
                return entry;
            }
            try {
                if (!isDisconnected(module.invoke(entryItem, entry))) {
                    return entry;
                }
                // A cache miss sends this video through the host's normal resolver.
                module.invoke(evictEntry, chain.getThisObject(), entry, true);
                if (module.isVerboseLoggingEnabled()) {
                    module.debug("dropped a Story preload whose IJK item was disconnected");
                }
                return null;
            } catch (Throwable failure) {
                logFailure(failure);
                return entry;
            }
        });
        // PlayableProvider.c0 calls the short PlayableCache.n lookup (20 code units); j0 also
        // calls it but evicts whatever it finds itself.
        module.deoptimizeFeatureMethod(selectVideo);
        // A preload still running at c0's lookup is handed over here, without another n().
        module.addHook("fail disconnected Story preload deliveries", deliverEntry, chain -> {
            if (module.isOn(Setting.STORY_PLAYBACK_RECOVERY) && !disconnectedItems.isEmpty()) {
                try {
                    Object entry = chain.getArg(0);
                    if (isDisconnected(module.invoke(entryItem, entry))) {
                        // The waiting selection evicts a failed entry and resolves again.
                        module.invoke(setEntryState, entry, PRELOAD_FAILED);
                        if (module.isVerboseLoggingEnabled()) {
                            module.debug("failed a late Story preload"
                                    + " whose IJK item was disconnected");
                        }
                    }
                } catch (Throwable failure) {
                    logFailure(failure);
                }
            }
            return chain.proceed();
        });
        // BackgroundPlayService calls H4() on every activity resume, and it would rebuild the
        // item from the MediaResource resolved before the disconnect.
        module.addHook("reload Story video instead of a stale restore", coreRestore, chain -> {
            if (!module.isOn(Setting.STORY_PLAYBACK_RECOVERY) || disconnectedItems.isEmpty()
                    || Looper.myLooper() != Looper.getMainLooper()) {
                return chain.proceed();
            }
            try {
                Object core = chain.getThisObject();
                Object player = storyPlayerOf(core);
                if (player != null && reloadIfDisconnected(player, core)) {
                    return false;
                }
            } catch (Throwable failure) {
                logFailure(failure);
            }
            return chain.proceed();
        });
        module.addHook("check Story video on resume", pagerResumed, chain -> {
            Object result = chain.proceed();
            if (module.isOn(Setting.STORY_PLAYBACK_RECOVERY)) {
                foregroundPager = new WeakReference<>(chain.getThisObject());
                scheduleReload();
            }
            return result;
        });
        module.addHook("check Story video after IJK error", playbackError, chain -> {
            Object result = chain.proceed();
            int code = (int) chain.getArg(2);
            if (module.isOn(Setting.STORY_PLAYBACK_RECOVERY)
                    && (code == ERROR_SERVICE_DISCONNECTED || code == ERROR_ILLEGAL_PREPARE)) {
                // Posting here, not from tt3.p0.C9, queues it behind the host's adapter release.
                scheduleReload();
            }
            return result;
        });
    }

    private void scheduleReload() {
        if (!disconnectedItems.isEmpty()) {
            mainHandler.post(this::reloadVisibleVideo);
        }
    }

    /** Whether a media item wraps an IJK item that was registered when the service died. */
    private boolean isDisconnected(Object mediaItem) throws Throwable {
        return mediaItemClass.isInstance(mediaItem)
                && disconnectedItems.contains(module.invoke(mediaItemIjkItem, mediaItem));
    }

    private void reloadVisibleVideo() {
        Object pager = foregroundPager.get();
        if (pager == null || !module.isOn(Setting.STORY_PLAYBACK_RECOVERY)) {
            return;
        }
        try {
            if (pagerForeground.getBoolean(pager) && (boolean) module.invoke(pagerActive, pager)) {
                Object player = pagerPlayer.get(pager);
                Object core = player != null ? playerCore.get(player) : null;
                if (core != null) {
                    reloadIfDisconnected(player, core);
                }
            }
        } catch (Throwable failure) {
            logFailure(failure);
        }
    }

    private Object storyPlayerOf(Object core) throws IllegalAccessException {
        Object pager = foregroundPager.get();
        Object player = pager != null ? pagerPlayer.get(pager) : null;
        return player != null && playerCore.get(player) == core ? player : null;
    }

    /**
     * Reloads the selected Story video through Story's own resolver, like swiping away and back,
     * when its core gave up on a disconnected IJK item. Returns whether a reload started.
     */
    private boolean reloadIfDisconnected(Object player, Object core) throws Throwable {
        if (!coreAbsent.getBoolean(core)) {
            return false;
        }
        Object context = coreContext.get(core);
        Object handler = playerHandler.get(player);
        int lostState = coreLostState.getInt(core);
        // The host releases the failed adapter in a posted r0() that takes whatever adapter is
        // current by then, so it must be gone first.
        if (context == null || contextAdapter.get(context) != null
                || lostState < PREPARING || lostState > PAUSED
                || !isDisconnected(contextItem.get(context))
                || (boolean) module.invoke(coreIsLive, core)
                || !(boolean) module.invoke(handlerOwnsItem, handler)) {
            return false;
        }
        Object provider = handlerProvider.get(handler);
        String id = (String) module.invoke(providerCurrentId, provider);
        long now = SystemClock.elapsedRealtime();
        if (id == null || (id.equals(reloadedId) && now < nextReloadAt)) {
            return false;
        }
        reloadedId = id;
        nextReloadAt = now + RETRY_INTERVAL_MS;
        // 0 also means unknown (IJK reports 0 once disconnected); Story then uses its own start.
        long position = contextLastPosition.getLong(context);
        module.invoke(providerReload, provider, null,
                lostState >= PLAYING && position > 0 ? Long.valueOf(position) : null, null);
        if (module.isVerboseLoggingEnabled()) {
            module.debug("reloaded the selected Story video after an IJK disconnect");
        }
        return true;
    }

    private Class<?> load(String name) throws ClassNotFoundException {
        return module.load(classLoader, name);
    }

    private void logFailure(Throwable failure) {
        if (module.isVerboseLoggingEnabled()) {
            module.debug("Story playback recovery skipped: " + failure);
        }
    }
}

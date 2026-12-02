package com.xjw.bilifix.in.feature.player;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseArray;

import com.xjw.bilifix.in.core.HookApi;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Recovers Story videos whose IJK items died with the {@code :ijkservice} process.
 *
 * <p>Items registered when the service disconnects are remembered; until then the other hooks
 * stop at an empty-set check. A preload holding such an item is dropped, or failed when it is
 * delivered later, so the host resolves the video again, and a selected video the host gave up
 * on is restored through its own {@code H4()}, because the host reconnects only once per player
 * core. Disconnects that happen while the switch is off go unnoticed.</p>
 */
public final class StoryPlaybackRecoveryHooks {
    private static final String IJK = "tv.danmaku.ijk.media.player.";
    private static final String STORY = "com.bilibili.video.story.player.";
    private static final int ERROR_SERVICE_DISCONNECTED = 10001;
    private static final int ERROR_ILLEGAL_PREPARE = 10010;
    private static final int PREPARING = 2;
    private static final int PREPARED = 3;
    private static final int PLAYING = 4;
    private static final int PAUSED = 5;
    /** {@code PlayableCache$a} state of a preload that failed, unrelated to the player states. */
    private static final int PRELOAD_FAILED = 3;
    /** A video failing again this soon after its restore is left to the host, so it cannot loop. */
    private static final long RETRY_INTERVAL_MS = 10_000L;

    private final HookApi module;
    private final ClassLoader classLoader;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    // isBinderAlive() cannot replace this: nothing links to the item binders' death, so it
    // turns false only after a failed call.
    private final Set<Object> disconnectedItems =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Class<?> adapterClass;
    private final Method adapterItem;
    private final Field pagerForeground;
    private final Method pagerActive;
    private final Field pagerPlayer;
    private final Field playerCore;
    private final Field playerHandler;
    private final Method handlerOwnsItem;
    private final Field coreContext;
    private final Field coreAbsent;
    private final Field coreRestoreState;
    private final Field coreAutoStart;
    private final Field coreItemParams;
    private final Method coreState;
    private final Method coreIsLive;
    private final Method coreRestore;
    private final Field contextAdapter;
    private final Field contextItem;
    private final Field contextLastPosition;
    private final Method paramsStartPosition;
    // Main thread only.
    private WeakReference<Object> foregroundPager = new WeakReference<>(null);
    private WeakReference<Object> restoredParams = new WeakReference<>(null);
    private long nextRestoreAt;

    public StoryPlaybackRecoveryHooks(HookApi module, ClassLoader classLoader)
            throws ReflectiveOperationException {
        this.module = module;
        this.classLoader = classLoader;
        adapterClass = load("qw3.a");
        adapterItem = module.declaredMethod(adapterClass, "z");
        Class<?> pager = load(STORY + "StoryPagerPlayer");
        pagerForeground = module.declaredField(pager, "H");
        pagerActive = module.declaredMethod(pager, "Z2");
        pagerPlayer = module.declaredField(pager, "e");
        Class<?> player = load(STORY + "StoryPlayer");
        playerCore = module.declaredField(player, "b");
        playerHandler = module.declaredField(player, "o");
        handlerOwnsItem = module.declaredMethod(load(STORY + "StoryVideoPlayHandler"), "l0");
        Class<?> core = load("tt3.p0");
        coreContext = module.declaredField(core, "b");
        coreAbsent = module.declaredField(core, "y");
        coreRestoreState = module.declaredField(core, "K");
        coreAutoStart = module.declaredField(core, "v");
        coreItemParams = module.declaredField(core, "I");
        coreState = module.declaredMethod(core, "getState");
        coreIsLive = module.declaredMethod(core, "B9");
        coreRestore = module.declaredMethod(core, "H4");
        Class<?> context = load("ow3.w");
        contextAdapter = module.declaredField(context, "a");
        contextItem = module.declaredField(context, "i");
        contextLastPosition = module.declaredField(context, "g");
        paramsStartPosition = module.declaredMethod(load("rw3.d"), "H", long.class);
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
        Method entryAdapter = module.declaredMethod(cacheEntry, "j");
        Method deliverEntry = module.declaredMethod(cacheEntry, "m", cacheEntry);
        Method setEntryState = module.declaredMethod(cacheEntry, "s", int.class);
        Method selectVideo = module.declaredMethod(
                load(STORY + "datasource.r"), "c0", int.class, boolean.class);
        Method pagerResumed = module.declaredMethod(load(STORY + "StoryPagerPlayer"), "r3");
        Class<?> context = load("ow3.w");
        Method playbackError = module.declaredMethod(context, "p0",
                context, load(IJK + "IMediaPlayer"), int.class, int.class);

        module.addHook("remember disconnected IJK items", serviceDisconnected, chain -> {
            if (!module.isStoryPlaybackRecoveryEnabled()) {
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
            if (entry == null || !module.isStoryPlaybackRecoveryEnabled()
                    || disconnectedItems.isEmpty()) {
                return entry;
            }
            try {
                if (!isDisconnected(module.invoke(entryAdapter, entry))) {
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
            if (module.isStoryPlaybackRecoveryEnabled() && !disconnectedItems.isEmpty()) {
                try {
                    Object entry = chain.getArg(0);
                    if (isDisconnected(module.invoke(entryAdapter, entry))) {
                        // The host's own failed state: the waiting selection evicts the entry
                        // and resolves the video again.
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
        module.addHook("check Story video on resume", pagerResumed, chain -> {
            Object result = chain.proceed();
            if (module.isStoryPlaybackRecoveryEnabled()) {
                foregroundPager = new WeakReference<>(chain.getThisObject());
                scheduleRestore();
            }
            return result;
        });
        module.addHook("check Story video after IJK error", playbackError, chain -> {
            Object result = chain.proceed();
            int code = (int) chain.getArg(2);
            if (module.isStoryPlaybackRecoveryEnabled()
                    && (code == ERROR_SERVICE_DISCONNECTED || code == ERROR_ILLEGAL_PREPARE)) {
                // Posting here, not from tt3.p0.C9, queues it behind the host's adapter release.
                scheduleRestore();
            }
            return result;
        });
    }

    private void scheduleRestore() {
        if (!disconnectedItems.isEmpty()) {
            mainHandler.post(this::restoreSelectedVideo);
        }
    }

    /** Whether a media item adapter wraps an IJK item that was alive when the service died. */
    private boolean isDisconnected(Object adapter) throws Throwable {
        return adapterClass.isInstance(adapter)
                && disconnectedItems.contains(module.invoke(adapterItem, adapter));
    }

    /** Restores the selected Story video when its core gave up on a disconnected IJK item. */
    private void restoreSelectedVideo() {
        Object pager = foregroundPager.get();
        if (pager == null || !module.isStoryPlaybackRecoveryEnabled()) {
            return;
        }
        try {
            if (!pagerForeground.getBoolean(pager)
                    || !(boolean) module.invoke(pagerActive, pager)) {
                return;
            }
            Object player = pagerPlayer.get(pager);
            Object core = player != null ? playerCore.get(player) : null;
            if (core == null || !coreAbsent.getBoolean(core)) {
                return;
            }
            Object context = coreContext.get(core);
            Object params = coreItemParams.get(core);
            int restoreState = coreRestoreState.getInt(core);
            // H4() clears the restore state when it declines, so only call it when it restores.
            // The failed adapter must be gone too: the host releases it in a posted r0() that
            // takes whatever adapter is current then, which would be the restored one.
            if (context == null || params == null || contextAdapter.get(context) != null
                    || restoreState < PREPARING || restoreState > PAUSED
                    || !isDisconnected(contextItem.get(context))
                    || (boolean) module.invoke(coreIsLive, core)
                    || !(boolean) module.invoke(handlerOwnsItem, playerHandler.get(player))) {
                return;
            }
            // H4() restores with the same item params and a new video replaces them, so they
            // identify the video and another one is never held back.
            long now = SystemClock.elapsedRealtime();
            if (params == restoredParams.get() && now < nextRestoreAt) {
                return;
            }
            restoredParams = new WeakReference<>(params);
            nextRestoreAt = now + RETRY_INTERVAL_MS;
            // After prepare the host resumes only state 4: keep a pause made after the failure,
            // and let a video that was still loading with autoStart play once restored.
            if ((int) module.invoke(coreState, core) == PAUSED) {
                coreRestoreState.setInt(core, PAUSED);
            } else if (restoreState <= PREPARED && coreAutoStart.getBoolean(core)) {
                coreRestoreState.setInt(core, PLAYING);
            }
            // 0 also means unknown: IJK reports 0 once disconnected and the clock fallback restarts
            // at 0 after each error, so keep the offset the params hold rather than rewind.
            long position = contextLastPosition.getLong(context);
            if (restoreState >= PLAYING && position > 0) {
                module.invoke(paramsStartPosition, params, position);
            }
            module.invoke(coreRestore, core);
            if (module.isVerboseLoggingEnabled()) {
                module.debug("restored the selected Story video after an IJK disconnect");
            }
        } catch (Throwable failure) {
            logFailure(failure);
        }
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

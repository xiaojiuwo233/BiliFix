package com.xjw.bilifix.in.core;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;

/**
 * Narrow facade exposed by the module entry point to individual feature packages.
 *
 * <p>Feature hooks depend on this interface instead of the concrete Xposed module so their
 * reflection, logging and setting dependencies remain explicit.</p>
 */
public interface HookApi {
    HostVersion hostVersion();

    void ensureFeatureSettings(Context context);

    boolean isArticleFixEnabled();

    boolean isDynamicArticleFixEnabled();

    boolean isImagePreviewEnabled();

    boolean isRegionFixEnabled();

    boolean isRelationFixEnabled();

    boolean isWalletFixEnabled();

    boolean isProfileIpLocationEnabled();

    boolean isCommentIpLocationEnabled();

    boolean isSpaceDomesticModulesEnabled();

    boolean isAiSubtitleEnabled();

    boolean isAiCommentTranslationEnabled();

    boolean isPaidEmoticonFixEnabled();

    boolean isSystemShareEnabled();

    boolean isAudioVideoSyncEnabled();

    boolean isStoryPlaybackRecoveryEnabled();

    boolean isPlaybackRouteSwitchEnabled();

    boolean isStoryAccurateSeekEnabled();

    boolean isFoldedCommentsEnabled();

    boolean isDomesticFeedEnabled();

    boolean isOfficialMessageFixEnabled();

    boolean isVerboseLoggingEnabled();

    /**
     * 改 proceed() 真正执行的那份原方法。
     * 只有原方法里直接调用了另一个也被 hook、而且短到可能被编译器并进去的方法时才需要，否则里面的 hook 不会走到。
     * 不满足这个条件不要调用，调用只会让原方法变慢。
     */
    boolean deoptimizeFeatureMethod(Method method);

    Class<?> load(ClassLoader classLoader, String name) throws ClassNotFoundException;

    Method declaredMethod(Class<?> owner, String name, Class<?>... parameterTypes)
            throws NoSuchMethodException;

    Method publicMethod(Class<?> owner, String name, Class<?>... parameterTypes)
            throws NoSuchMethodException;

    Field declaredField(Class<?> owner, String name) throws NoSuchFieldException;

    Object invoke(Method method, Object receiver, Object... args) throws Throwable;

    void addHook(String label, Method method, XposedInterface.Hooker hooker);

    void debug(String message);

    void info(String message);

    void warn(String message);

    void error(String message, Throwable throwable);

    /** Installs one independent hook group; a failure is logged and leaves other groups alone. */
    default void installGroup(String label, ThrowingAction action) {
        try {
            action.run();
            info("hook group ready: " + label);
        } catch (Throwable throwable) {
            error("hook group unavailable: " + label, throwable);
        }
    }

    /** Admits the first {@code initialCount} events, then every {@code interval}-th one. */
    static boolean shouldSample(int sequence, int initialCount, int interval) {
        return sequence <= initialCount || sequence % interval == 0;
    }

    /** Runs {@code action} with {@code scope} set to {@code value}, restoring the outer value. */
    static <T> Object withScope(ThreadLocal<T> scope, T value, ThrowingSupplier action)
            throws Throwable {
        T previous = scope.get();
        scope.set(value);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                scope.remove();
            } else {
                scope.set(previous);
            }
        }
    }

    /** Synchronized access-ordered map that evicts its eldest entry past {@code maxEntries}. */
    static <K, V> Map<K, V> boundedMap(int maxEntries) {
        return Collections.synchronizedMap(
                new LinkedHashMap<K, V>(maxEntries + 1, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                        return size() > maxEntries;
                    }
                });
    }

    @FunctionalInterface
    interface ThrowingAction {
        void run() throws Throwable;
    }

    @FunctionalInterface
    interface ThrowingSupplier {
        Object get() throws Throwable;
    }
}

package com.xjw.bilifix.in.feature.player;

import android.os.Bundle;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.IjkOptionHub;
import com.xjw.bilifix.in.core.Setting;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Seeks Story videos to the chosen position instead of the keyframe IJK snaps to. */
public final class StoryAccurateSeekHooks {
    private static final String TIMEOUT_OPTION = "accurate-seek-timeout";
    private static final long HOST_STORY_TIMEOUT_MS = 50L;
    private static final long STORY_TIMEOUT_MS = 1000L;

    private final HookApi module;
    private final ClassLoader classLoader;
    private final IjkOptionHub optionHub;

    public StoryAccurateSeekHooks(HookApi module, ClassLoader classLoader, IjkOptionHub optionHub) {
        this.module = module;
        this.classLoader = classLoader;
        this.optionHub = optionHub;
    }

    public void install() throws ReflectiveOperationException {
        Class<?> core = load("tt3.p0");
        Method seek = module.declaredMethod(core, "B0", int.class, boolean.class);
        Field coreContext = module.declaredField(core, "b");
        Field contextItem = module.declaredField(load("ow3.w"), "i");
        Class<?> mediaItem = load("qw3.a");
        Method mediaItemIjkItem = module.declaredMethod(mediaItem, "z");
        Method isStory = module.declaredMethod(
                load("tv.danmaku.ijk.media.player.IjkMediaPlayerItem"), "isStory");

        module.addHook("accurate Story seeks", seek, chain -> {
            if (!module.isOn(Setting.STORY_ACCURATE_SEEK) || (boolean) chain.getArg(1)) {
                return chain.proceed();
            }
            boolean story = false;
            try {
                Object context = coreContext.get(chain.getThisObject());
                Object item = context != null ? contextItem.get(context) : null;
                story = mediaItem.isInstance(item)
                        && (boolean) module.invoke(isStory, module.invoke(mediaItemIjkItem, item));
            } catch (Throwable failure) {
                if (module.isVerboseLoggingEnabled()) {
                    module.debug("Story accurate seek skipped: " + failure);
                }
            }
            if (!story) {
                return chain.proceed();
            }
            // IJK applies Story's 50 ms accurate-seek timeout only to flag 0 seeks.
            Object[] args = chain.getArgs().toArray();
            args[1] = true;
            return chain.proceed(args);
        });
        // IJK's own reseeks (stream switches) still use the item timeout; bounded, unlike user seeks.
        optionHub.addRewriter(IjkOptionHub.ITEM_OPTIONS, options -> {
            if (!module.isOn(Setting.STORY_ACCURATE_SEEK)
                    || options.getLong("is_story", 0L) != 1L
                    || options.getLong(TIMEOUT_OPTION, -1L) != HOST_STORY_TIMEOUT_MS) {
                return null;
            }
            Bundle adjusted = new Bundle(options);
            adjusted.putLong(TIMEOUT_OPTION, STORY_TIMEOUT_MS);
            return adjusted;
        });
    }

    private Class<?> load(String name) throws ClassNotFoundException {
        return module.load(classLoader, name);
    }
}

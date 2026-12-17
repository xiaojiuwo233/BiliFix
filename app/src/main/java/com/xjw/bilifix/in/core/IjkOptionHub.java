package com.xjw.bilifix.in.core;

import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Shares the one hook on the option bundles the host sends to each IJK player item. */
public final class IjkOptionHub {
    /** Categories of {@code IIjkMediaPlayerItem.setOptionBundle}, as the host uses them. */
    public static final int PLAYER_OPTIONS = 3;
    public static final int ITEM_OPTIONS = 4;

    /** Returns a changed copy of the options, or null to keep them. Never modifies the argument. */
    @FunctionalInterface
    public interface Rewriter {
        Bundle rewrite(Bundle options) throws Throwable;
    }

    private static final class Entry {
        final int category;
        final Rewriter rewriter;

        Entry(int category, Rewriter rewriter) {
            this.category = category;
            this.rewriter = rewriter;
        }
    }

    private final HookApi module;
    private final ClassLoader classLoader;
    private final List<Entry> rewriters = new CopyOnWriteArrayList<>();
    private final AtomicInteger failures = new AtomicInteger();
    private boolean installed;

    public IjkOptionHub(HookApi module, ClassLoader classLoader) {
        this.module = module;
        this.classLoader = classLoader;
    }

    public synchronized void addRewriter(int category, Rewriter rewriter) {
        rewriters.add(new Entry(category, rewriter));
    }

    public synchronized void install() {
        if (installed || rewriters.isEmpty()) {
            return;
        }
        installed = true;
        module.installGroup("IJK shared item options", this::installHook);
    }

    private void installHook() throws Throwable {
        Class<?> proxy = module.load(classLoader,
                "tv.danmaku.ijk.media.player.IIjkMediaPlayerItem$Stub$Proxy");
        Method setOptionBundle = module.declaredMethod(
                proxy, "setOptionBundle", int.class, Bundle.class);
        module.addHook("IJK shared item options", setOptionBundle, chain -> {
            Object original = chain.getArg(1);
            if (!(original instanceof Bundle)) {
                return chain.proceed();
            }
            int category = (Integer) chain.getArg(0);
            Bundle options = (Bundle) original;
            for (Entry entry : rewriters) {
                if (entry.category != category) {
                    continue;
                }
                try {
                    Bundle rewritten = entry.rewriter.rewrite(options);
                    if (rewritten != null) {
                        options = rewritten;
                    }
                } catch (Throwable throwable) {
                    if (HookApi.shouldSample(failures.incrementAndGet(), 3, 50)) {
                        module.error("IJK option rewrite failed; options kept", throwable);
                    }
                }
            }
            if (options == original) {
                return chain.proceed();
            }
            Object[] args = chain.getArgs().toArray();
            args[1] = options;
            return chain.proceed(args);
        });
    }
}

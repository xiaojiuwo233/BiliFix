package com.xjw.bilifix.in.feature.player;

import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import com.xjw.bilifix.in.core.HookApi;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;

/** Puts an independent mirror ahead of an alias of the primary in IJK's DASH backup order. */
public final class PlaybackRouteHooks {
    private static final String IJK = "tv.danmaku.ijk.media.player.";
    private static final String[] GROUPS = {"dash_video_264", "dash_video_265", "dash_video_audio"};

    private final HookApi module;
    private final ClassLoader classLoader;

    public PlaybackRouteHooks(HookApi module, ClassLoader classLoader) {
        this.module = module;
        this.classLoader = classLoader;
    }

    public void install() throws ReflectiveOperationException {
        Class<?> item = module.load(classLoader, IJK + "IjkMediaPlayerItem");
        Class<?> config = module.load(classLoader, IJK + "IjkMediaConfigParams");
        Method toDashBundle = module.declaredMethod(item, "mediaAssetToDashBundle");
        Field itemConfig = module.declaredField(item, "mIjkMediaConfigParams");
        Method itemIsStory = module.declaredMethod(item, "isStory");
        Field p2p = module.declaredField(config, "mEnableP2PDownload");
        Field storyP2p = module.declaredField(config, "mEnableStoryP2PDownload");
        module.addHook("order IJK DASH backups", toDashBundle, chain -> {
            Object result = chain.proceed();
            // Sources IJK re-requests from its Binder callback keep the host's order.
            if (!module.isPlaybackRouteSwitchEnabled() || !(result instanceof Bundle dash)
                    || Binder.getCallingPid() != Process.myPid()) {
                return result;
            }
            try {
                Object player = chain.getThisObject();
                int swapped = preferIndependentBackup(dash, () -> {
                    Object params = itemConfig.get(player);
                    return params != null && p2p.getBoolean(params)
                            && (!(Boolean) module.invoke(itemIsStory, player)
                            || storyP2p.getBoolean(params));
                });
                if (swapped > 0 && module.isVerboseLoggingEnabled()) {
                    module.debug("IJK DASH backups reordered: tracks=" + swapped);
                }
            } catch (Throwable failure) {
                if (module.isVerboseLoggingEnabled()) {
                    module.debug("IJK DASH backups left as is: "
                            + failure.getClass().getSimpleName());
                }
            }
            return result;
        });
    }

    private static int preferIndependentBackup(Bundle dash, HookApi.ThrowingSupplier p2pPath)
            throws Throwable {
        int swapped = 0;
        for (String groupKey : GROUPS) {
            Bundle group = dash.getBundle(groupKey);
            Bundle base = group != null ? group.getBundle("dash_base_url") : null;
            Bundle backup0 = base != null ? group.getBundle("dash_backup_url0") : null;
            Bundle backup1 = backup0 != null ? group.getBundle("dash_backup_url1") : null;
            if (backup1 == null || backup1.isEmpty()) {
                continue;
            }
            for (String id : base.keySet()) {
                String second = backup1.getString(id);
                String first = second != null ? backup0.getString(id) : null;
                String head = first != null ? base.getString(id) : null;
                String primary = endpoint(head);
                if (primary == null || !primary.equals(endpoint(first))) {
                    continue;
                }
                String other = endpoint(second);
                if (other != null && !other.equals(primary) && sameFile(head, first, second)
                        && isUnique(group.getIntArray("dash_id"), id)) {
                    if (swapped == 0 && Boolean.TRUE.equals(p2pPath.get())) {
                        return 0;
                    }
                    backup0.putString(id, second);
                    backup1.putString(id, first);
                    swapped++;
                }
            }
        }
        return swapped;
    }

    private static boolean isUnique(int[] ids, String id) {
        int count = 0;
        for (int value : ids != null ? ids : new int[0]) {
            if (id.equals(Integer.toString(value))) {
                count++;
            }
        }
        return count == 1;
    }

    private static boolean sameFile(String primary, String first, String second) {
        String name = fileName(primary);
        return !name.isEmpty() && name.equals(fileName(first)) && name.equals(fileName(second));
    }

    private static String fileName(String url) {
        int query = url.indexOf('?');
        int end = query < 0 ? url.length() : query;
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(url.lastIndexOf('/', end - 1) + 1, end);
    }

    private static String endpoint(String url) {
        Uri uri = url != null ? Uri.parse(url) : null;
        String scheme = uri != null ? uri.getScheme() : null;
        int defaultPort = "https".equalsIgnoreCase(scheme) ? 443
                : "http".equalsIgnoreCase(scheme) ? 80 : -1;
        String host = defaultPort > 0 ? uri.getHost() : null;
        return host == null ? null
                : host.toLowerCase(Locale.ROOT) + ':' + (uri.getPort() > 0 ? uri.getPort() : defaultPort);
    }
}

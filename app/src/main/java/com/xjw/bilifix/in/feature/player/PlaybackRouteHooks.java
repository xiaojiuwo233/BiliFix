package com.xjw.bilifix.in.feature.player;

import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import com.xjw.bilifix.in.core.HookApi;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;

/** Orders IJK DASH routes: regular CDN before PCDN, and another node before an alias of the primary. */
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
        module.addHook("order IJK DASH routes", toDashBundle, chain -> {
            Object result = chain.proceed();
            // Sources IJK re-requests from its Binder callback keep the host's order.
            if (!module.isPlaybackRouteSwitchEnabled() || !(result instanceof Bundle dash)
                    || Binder.getCallingPid() != Process.myPid()) {
                return result;
            }
            try {
                Object player = chain.getThisObject();
                int changed = reorder(dash, () -> {
                    Object params = itemConfig.get(player);
                    return params != null && p2p.getBoolean(params)
                            && (!(Boolean) module.invoke(itemIsStory, player)
                            || storyP2p.getBoolean(params));
                });
                if (changed > 0 && module.isVerboseLoggingEnabled()) {
                    module.debug("IJK DASH routes reordered: tracks=" + changed);
                }
            } catch (Throwable failure) {
                if (module.isVerboseLoggingEnabled()) {
                    module.debug("IJK DASH routes left as is: "
                            + failure.getClass().getSimpleName());
                }
            }
            return result;
        });
    }

    private static int reorder(Bundle dash, HookApi.ThrowingSupplier p2pPath) throws Throwable {
        int changed = 0;
        for (String groupKey : GROUPS) {
            Bundle group = dash.getBundle(groupKey);
            Bundle base = group != null ? group.getBundle("dash_base_url") : null;
            Bundle backup0 = base != null ? group.getBundle("dash_backup_url0") : null;
            Bundle backup1 = backup0 != null ? group.getBundle("dash_backup_url1") : null;
            if (backup1 == null || backup1.isEmpty()) {
                continue;
            }
            for (String id : base.keySet()) {
                String[] urls = {base.getString(id), backup0.getString(id), backup1.getString(id)};
                int[] order = routeOrder(urls);
                if (order == null || !isUnique(group.getIntArray("dash_id"), id)) {
                    continue;
                }
                if (changed == 0 && Boolean.TRUE.equals(p2pPath.get())) {
                    return 0;
                }
                base.putString(id, urls[order[0]]);
                backup0.putString(id, urls[order[1]]);
                backup1.putString(id, urls[order[2]]);
                changed++;
            }
        }
        return changed;
    }

    private static int[] routeOrder(String[] urls) {
        String[] ends = new String[urls.length];
        for (int i = 0; i < urls.length; i++) {
            ends[i] = endpoint(urls[i]);
            if (ends[i] == null) {
                return null;
            }
        }
        if (!interchangeable(urls)) {
            return null;
        }
        int[] order = new int[urls.length];
        int next = 0;
        // Regular CDN before PCDN, each group in the host's order.
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < urls.length; i++) {
                if (isPcdn(ends[i]) == (pass == 1)) {
                    order[next++] = i;
                }
            }
        }
        // A retry on an alias of the primary reaches the same node again.
        if (ends[order[0]].equals(ends[order[1]]) && !ends[order[0]].equals(ends[order[2]])) {
            int alias = order[1];
            order[1] = order[2];
            order[2] = alias;
        }
        return order[0] == 0 && order[1] == 1 ? null : order;
    }

    private static boolean isPcdn(String endpoint) {
        String host = endpoint.substring(0, endpoint.lastIndexOf(':'));
        // No top-level domain ends in a digit, so this is an IPv4 literal.
        return Character.isDigit(host.charAt(host.length() - 1))
                || host.contains(".mcdn.bilivideo.") || host.contains("302ppio")
                || host.endsWith(".mountaintoys.cn") || host.endsWith(".szbdyd.com");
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

    private static boolean interchangeable(String[] urls) {
        String name = fileName(urls[0]);
        boolean freeData = urls[0].contains("free_traffic=1");
        // IJK reverts a retry to another file name; a free-data tag must not be dropped.
        for (String url : urls) {
            if (name.isEmpty() || !name.equals(fileName(url))
                    || url.contains("free_traffic=1") != freeData) {
                return false;
            }
        }
        return true;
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
        return host == null || host.isEmpty() ? null
                : host.toLowerCase(Locale.ROOT) + ':' + (uri.getPort() > 0 ? uri.getPort() : defaultPort);
    }
}

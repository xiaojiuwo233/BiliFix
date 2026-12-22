package com.xjw.bilifix.in.feature.player;

import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.Setting;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;

/** Keeps IJK DASH tracks off PCDN, moving PCDN-only tracks to the source's UPOS mirror, and tries other nodes before aliases. */
public final class PlaybackRouteHooks {
    private static final String IJK = "tv.danmaku.ijk.media.player.";
    private static final String[] GROUPS = {"dash_video_264", "dash_video_265", "dash_video_audio"};
    private static final String[] SLOTS = {"dash_base_url", "dash_backup_url0", "dash_backup_url1"};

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
            if (!module.isOn(Setting.PLAYBACK_ROUTE_SWITCH) || !(result instanceof Bundle dash)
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
                String[] routed = route(urls, dash);
                if (routed == null || !isUnique(group.getIntArray("dash_id"), id)) {
                    continue;
                }
                if (changed == 0 && Boolean.TRUE.equals(p2pPath.get())) {
                    return 0;
                }
                base.putString(id, routed[0]);
                backup0.putString(id, routed[1]);
                backup1.putString(id, routed[2]);
                changed++;
            }
        }
        return changed;
    }

    private static String[] route(String[] urls, Bundle dash) {
        String[] ends = new String[urls.length];
        int[] rank = new int[urls.length];
        for (int i = 0; i < urls.length; i++) {
            ends[i] = endpoint(urls[i]);
            if (ends[i] == null) {
                return null;
            }
            rank[i] = isPcdn(ends[i]) ? 2 : 0;
            for (int j = 0; j < i; j++) {
                // A retry on an alias reaches the same node again.
                if (ends[j].equals(ends[i])) {
                    rank[i]++;
                    break;
                }
            }
        }
        if (!interchangeable(urls)) {
            return null;
        }
        int[] order = new int[urls.length];
        int next = 0;
        int regular = 0;
        for (int r = 0; r < 4; r++) {
            for (int i = 0; i < urls.length; i++) {
                if (rank[i] == r) {
                    order[next++] = i;
                }
            }
            if (r == 1) {
                regular = next;
            }
        }
        if (regular > 0) {
            // No PCDN backup: IJK takes the next slot on any retry and stays there while it is slow.
            for (int i = regular; i < urls.length; i++) {
                order[i] = order[i - regular];
            }
        } else {
            String[] moved = onMirror(urls, dash);
            if (moved != null) {
                return moved;
            }
        }
        return order[0] == 0 && order[1] == 1 && order[2] == 2 ? null
                : new String[] {urls[order[0]], urls[order[1]], urls[order[2]]};
    }

    private static String[] onMirror(String[] urls, Bundle dash) {
        for (String url : urls) {
            int path = pathStart(url);
            // A mirror accepts the signature of a plain UPOS path, not of the /v1/resource/ form.
            if (url.startsWith("/upgcxcode/", path)) {
                String mirror = mirror(dash);
                if (mirror == null) {
                    return null;
                }
                String moved = mirror + url.substring(path);
                return new String[] {moved, moved, moved};
            }
        }
        return null;
    }

    /** The scheme and authority of the first UPOS mirror the host offered in this source. */
    private static String mirror(Bundle dash) {
        for (String groupKey : GROUPS) {
            Bundle group = dash.getBundle(groupKey);
            for (String slot : SLOTS) {
                Bundle urls = group != null ? group.getBundle(slot) : null;
                if (urls == null) {
                    continue;
                }
                for (String id : urls.keySet()) {
                    String url = urls.getString(id);
                    String end = endpoint(url);
                    int path = end != null ? pathStart(url) : -1;
                    if (path > 0 && end.startsWith("upos-") && !end.contains("-302")) {
                        return url.substring(0, path);
                    }
                }
            }
        }
        return null;
    }

    private static int pathStart(String url) {
        return url.indexOf('/', url.indexOf("://") + 3);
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

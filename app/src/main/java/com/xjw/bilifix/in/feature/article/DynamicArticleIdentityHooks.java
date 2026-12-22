package com.xjw.bilifix.in.feature.article;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.MossHookHub;
import com.xjw.bilifix.in.core.MossIdentity;
import com.xjw.bilifix.in.core.Setting;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Restores the Opus cards the server withholds from the legacy client's dynamic feeds. */
public final class DynamicArticleIdentityHooks {
    private static final String SERVICE = "bilibili.app.dynamic.v2.Dynamic/";
    private static final Set<String> READ_METHODS = new HashSet<>(Arrays.asList(
            "DynAll",
            "DynAllPersonal",
            "DynDetail",
            "DynDetails",
            "DynFriend",
            "DynSearch",
            "DynServerDetails",
            "DynSpace",
            "DynSpaceSearchDetails",
            "DynUnLoginRcmd",
            "DynVideo",
            "DynVideoPersonal"));

    private final HookApi module;
    private final ClassLoader classLoader;
    private final MossHookHub mossHub;

    public DynamicArticleIdentityHooks(
            HookApi module, ClassLoader classLoader, MossHookHub mossHub) {
        this.module = module;
        this.classLoader = classLoader;
        this.mossHub = mossHub;
    }

    public void install() {
        mossHub.addOutgoingHeaderRewriter(Setting.DYNAMIC_ARTICLE_FIX,
                rpc -> rpc.startsWith(SERVICE)
                        && READ_METHODS.contains(rpc.substring(SERVICE.length())),
                MossIdentity::useModernVersion);
        module.installGroup("following most-visited live entries",
                () -> new FollowingLiveEntriesHooks(module, classLoader, mossHub).install());
    }
}

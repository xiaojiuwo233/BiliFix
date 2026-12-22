package com.xjw.bilifix.in.feature.location;

import android.content.Context;
import android.net.Uri;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.HostApplication;
import com.xjw.bilifix.in.core.MossHookHub;
import com.xjw.bilifix.in.core.MossIdentity;
import com.xjw.bilifix.in.core.RestHookHub;
import com.xjw.bilifix.in.core.Setting;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;

/** Supplies the request identity the server needs for IP locations and domestic profile modules. */
public final class IpLocationHooks {
    private static final String PROFILE_PATH = "/x/v2/space";
    private static final String COMMENT_PATH_PREFIX = "/x/v2/reply";
    private static final String REPLY_SERVICE = "bilibili.main.community.reply.v1.Reply/";
    private static final String AUTHORIZATION_PREFIX = "identify_v1 ";
    private static final String CHANNEL = "master";
    private static final int COMMENT_APP_ID = 5;

    private enum Identity {
        PROFILE("android", 8880300, "8.88.0",
                "{\"appId\":1,\"platform\":3,\"version\":\"8.88.0\",\"abtest\":\"\"}"),
        COMMENT("android_hd", 2001100, "2.0.1", null);

        final String mobiApp;
        final int build;
        final String versionName;
        final String statistics;

        Identity(String mobiApp, int build, String versionName, String statistics) {
            this.mobiApp = mobiApp;
            this.build = build;
            this.versionName = versionName;
            this.statistics = statistics;
        }
    }

    /** BiliSpace fields that only ever carry domestic-exclusive modules. */
    private static final String[] MODULE_FIELDS = {
            "entries",                  // entry: the 小店 / 充电 / 大航海 row
            "buttonEntranceList",       // space_button_list
            "chargeResult",             // elec
            "digitalButton",            // digital_button
            "nftFaceButton",            // nft_face_button
            "nftShowModule",            // nft_show_module
            "fansAchievementEffect",    // fans_effect
            "spaceGame",                // play_game
            "cheeseVideo",              // cheese: 课堂
            "mall",                     // 小店
            "mallCustomContainerPath",  // ad_container_path
            "guard",                    // 大航海
            "adV2",                     // ad_source_content_v2: the 小店 entrance
            "ad",                       // ad_source_content
            "contractResource",         // contract_resource
    };

    private static final Set<String> DOMESTIC_TAB_PARAMS = setOf(
            "shop", "mall", "cheese", "class", "game", "comic", "elec", "charge", "nft");

    private static final Set<String> COMMENT_READ_METHODS = setOf(
            "MainList",
            "DetailList",
            "DialogList",
            "PreviewList",
            "ReplyInfo",
            "SearchItem",
            "SearchItemPreHook",
            "ShareRepliesInfo");

    private static final Set<String> COMMENT_READ_PATHS = setOf(
            "/x/v2/reply",
            "/x/v2/reply/main",
            "/x/v2/reply/reply",
            "/x/v2/reply/reply/cursor",
            "/x/v2/reply/folded",
            "/x/v2/reply/reply/folded",
            "/x/v2/reply/msg_feed_list");

    private final HookApi module;
    private final ClassLoader classLoader;
    private final MossHookHub mossHub;
    private final RestHookHub restHub;
    private final ThreadLocal<Identity> restIdentity = new ThreadLocal<>();
    private boolean restIdentityRegistered;

    public IpLocationHooks(HookApi module, ClassLoader classLoader,
            MossHookHub mossHub, RestHookHub restHub) {
        this.module = module;
        this.classLoader = classLoader;
        this.mossHub = mossHub;
        this.restHub = restHub;
    }

    /** Profile half: also carries the domestic space modules, so either switch installs it. */
    public void installProfile() {
        registerRestIdentity();
        module.installGroup("profile response filter", this::installProfileFilter);
    }

    /** Comment half: deprecated, the host now receives comment locations natively. */
    public void installComment() {
        registerRestIdentity();
        module.installGroup("comment request identity", this::registerCommentIdentity);
    }

    private boolean isEnabled(Identity identity) {
        return identity == Identity.PROFILE
                ? module.isOn(Setting.PROFILE_IP_LOCATION)
                        || module.isOn(Setting.SPACE_DOMESTIC_MODULES)
                : module.isOn(Setting.COMMENT_IP_LOCATION);
    }

    private void registerRestIdentity() {
        if (restIdentityRegistered) {
            return;
        }
        restIdentityRegistered = true;
        restHub.addRequestScope(new RestHookHub.RequestScope() {
            @Override
            public boolean matches(String url, String verb) {
                Identity identity = identityOf(url, verb);
                return identity != null && isEnabled(identity);
            }

            @Override
            public Object around(String url, String verb, XposedInterface.Chain chain,
                    Object[] args, RestHookHub.Next next) throws Throwable {
                return HookApi.withScope(
                        restIdentity, identityOf(url, verb), () -> next.proceed(args));
            }
        });
        restHub.addCommonParamListener(value -> {
            Identity identity = restIdentity.get();
            if (identity == null) {
                return;
            }
            // The appkey stays the host's: it decides which secret signs the query.
            @SuppressWarnings("unchecked")
            Map<Object, Object> parameters = (Map<Object, Object>) value;
            parameters.put("mobi_app", identity.mobiApp);
            parameters.put("build", String.valueOf(identity.build));
            parameters.put("channel", CHANNEL);
            if (identity.statistics != null) {
                parameters.put("statistics", identity.statistics);
            }
        });
        restHub.addUserAgentRewriter(original -> {
            Identity identity = restIdentity.get();
            return identity == null ? original : original
                    .replace("BiliDroid/3.20.4", "BiliDroid/" + identity.versionName)
                    .replace("mobi_app/android_i", "mobi_app/" + identity.mobiApp)
                    .replace("build/8230800", "build/" + identity.build)
                    .replace("innerVer/8230800", "innerVer/" + identity.build)
                    .replace("channel/biliintl", "channel/" + CHANNEL);
        });
    }

    private static Identity identityOf(String url, String verb) {
        if (!"GET".equalsIgnoreCase(verb)
                || !(url.contains(PROFILE_PATH) || url.contains(COMMENT_PATH_PREFIX))) {
            return null;
        }
        Uri uri = Uri.parse(url);
        String path = uri.getEncodedPath();
        if ("app.bilibili.com".equalsIgnoreCase(uri.getHost()) && PROFILE_PATH.equals(path)) {
            return Identity.PROFILE;
        }
        return "api.bilibili.com".equalsIgnoreCase(uri.getHost())
                && COMMENT_READ_PATHS.contains(path) ? Identity.COMMENT : null;
    }

    private void registerCommentIdentity() throws Throwable {
        Class<?> accountClass = module.load(classLoader, "com.bilibili.lib.accounts.i");
        Method accountInstance = module.declaredMethod(accountClass, "i", Context.class);
        Method accountAccessKey = module.declaredMethod(accountClass, "j");
        Identity identity = Identity.COMMENT;
        mossHub.addOutgoingHeaderRewriter(Setting.COMMENT_IP_LOCATION,
                rpc -> rpc.startsWith(REPLY_SERVICE)
                        && COMMENT_READ_METHODS.contains(rpc.substring(REPLY_SERVICE.length())),
                headers -> {
                    headers.patch(MossIdentity.METADATA,
                            MossIdentity.METADATA_MOBI_APP, identity.mobiApp,
                            MossIdentity.METADATA_BUILD, identity.build,
                            MossIdentity.METADATA_CHANNEL, CHANNEL);
                    headers.patch(MossIdentity.DEVICE,
                            MossIdentity.DEVICE_APP_ID, COMMENT_APP_ID,
                            MossIdentity.DEVICE_BUILD, identity.build,
                            MossIdentity.DEVICE_MOBI_APP, identity.mobiApp,
                            MossIdentity.DEVICE_CHANNEL, CHANNEL,
                            MossIdentity.DEVICE_VERSION_NAME, identity.versionName);
                    headers.patch(MossIdentity.FAWKES,
                            MossIdentity.FAWKES_APPKEY, identity.mobiApp);
                    // Read live: tokens refresh and accounts switch between requests.
                    Context context = HostApplication.get();
                    Object account = context == null
                            ? null : module.invoke(accountInstance, null, context);
                    String accessKey = account == null
                            ? null : (String) module.invoke(accountAccessKey, account);
                    if (accessKey == null || accessKey.isEmpty()) {
                        return;
                    }
                    headers.patch(MossIdentity.METADATA,
                            MossIdentity.METADATA_ACCESS_KEY, accessKey);
                    String authorization = headers.ascii("authorization");
                    if (authorization == null || authorization.isEmpty()
                            || authorization.startsWith(AUTHORIZATION_PREFIX)) {
                        headers.ascii("authorization", AUTHORIZATION_PREFIX + accessKey);
                    }
                });
    }

    /** Takes out the half whose switch is off; every host callback receives this one object. */
    private void installProfileFilter() throws Throwable {
        String api = "com.bilibili.app.authorspace.api.";
        Class<?> spaceClass = module.load(classLoader, api + "BiliSpace");
        Field card = module.declaredField(spaceClass, "card");
        Field cardTags = module.declaredField(
                module.load(classLoader, api + "BiliMemberCard"), "tags");
        Field tagType = module.declaredField(
                module.load(classLoader, api + "BiliHeaderTag"), "type");
        Field tabs = module.declaredField(spaceClass, "tab");
        Field tabParam = module.declaredField(
                module.load(classLoader, api + "BiliSpace$Tab"), "param");
        Field mallType = module.declaredField(spaceClass, "mallType");
        List<Field> moduleFields = new ArrayList<>();
        for (String name : MODULE_FIELDS) {
            moduleFields.add(module.declaredField(spaceClass, name));
        }
        Class<?> envelopeClass = module.load(classLoader, "com.bilibili.okretro.GeneralResponse");
        Field data = module.declaredField(envelopeClass, "data");
        Method body = module.declaredMethod(module.load(classLoader, "retrofit2.b0"), "a");
        // 410 code units: too large to be inlined into rx1.a.execute.
        Method parseResponse = module.declaredMethod(module.load(classLoader, "rx1.a"), "r",
                module.load(classLoader, "okhttp3.d0"));

        module.addHook("profile response filter", parseResponse, chain -> {
            Object response = chain.proceed();
            boolean showLocation = module.isOn(Setting.PROFILE_IP_LOCATION);
            // Both on hides nothing; both off sent the host's own identity and must stay untouched.
            if (response == null || showLocation == module.isOn(Setting.SPACE_DOMESTIC_MODULES)) {
                return response;
            }
            Object envelope = module.invoke(body, response);
            Object space = envelopeClass.isInstance(envelope) ? data.get(envelope) : null;
            if (!spaceClass.isInstance(space)) {
                return response;
            }
            if (showLocation) {
                for (Field field : moduleFields) {
                    field.set(space, null);
                }
                mallType.setInt(space, 0);
                dropEntries(space, tabs, tabParam, DOMESTIC_TAB_PARAMS);
            } else {
                // School and brand tags share this list.
                dropEntries(card.get(space), cardTags, tagType, Collections.singleton("location"));
            }
            return response;
        });
    }

    /** Replaces a list field with a copy that lacks the entries whose key is in {@code keys}. */
    private static void dropEntries(Object owner, Field list, Field key, Set<String> keys)
            throws IllegalAccessException {
        List<?> entries = owner == null ? null : (List<?>) list.get(owner);
        if (entries == null) {
            return;
        }
        List<Object> kept = new ArrayList<>(entries.size());
        for (Object entry : entries) {
            if (entry == null || !keys.contains((String) key.get(entry))) {
                kept.add(entry);
            }
        }
        list.set(owner, kept);
    }

    private static Set<String> setOf(String... values) {
        return new HashSet<>(Arrays.asList(values));
    }
}

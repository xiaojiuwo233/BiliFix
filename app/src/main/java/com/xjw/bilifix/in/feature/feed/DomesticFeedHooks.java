package com.xjw.bilifix.in.feature.feed;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.RestHookHub;
import com.xjw.bilifix.in.core.Setting;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Requests the home feed as the domestic client and drops the ads that identity brings. */
public final class DomesticFeedHooks {
    private static final String MOBI_APP = "android";
    private static final String APP_KEY = "1d8b6e7d45233436";
    private static final String APP_SECRET = "560c52ccd288fed045859ed18bffd973";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final HookApi module;
    private final ClassLoader classLoader;
    private final RestHookHub restHub;
    private final AtomicInteger filterSequence = new AtomicInteger();
    private final AtomicInteger filterFailures = new AtomicInteger();

    private Class<?> feedInterceptorClass;
    private Method encodeQuery;
    private Constructor<?> signedQueryConstructor;
    private Field responseData;
    private Class<?> feedResponseClass;
    private Field feedItems;
    private Field itemAdInfo;
    private Field itemIsAd;
    private Field itemCardGoto;
    private Field itemCardType;
    private Method itemIsAdCard;
    private Method adInfoIsAd;
    private Method adInfoCreativeId;
    private Method adInfoNatureAd;
    private Class<?> bannerClass;
    private Field bannerItems;
    private Field bannerAd;

    public DomesticFeedHooks(HookApi module, ClassLoader classLoader, RestHookHub restHub) {
        this.module = module;
        this.classLoader = classLoader;
        this.restHub = restHub;
    }

    public void install() {
        // One group: the identity is only switched once the ad filter is in place.
        module.installGroup("domestic feed", this::installAll);
    }

    private void installAll() throws Throwable {
        feedInterceptorClass = module.load(
                classLoader, "com.bilibili.pegasus.utils.TMIndexParamInterceptor");
        Class<?> signedQueryClass = module.load(
                classLoader, "com.bilibili.nativelibrary.SignedQuery");
        encodeQuery = module.declaredMethod(signedQueryClass, "r", Map.class);
        signedQueryConstructor = signedQueryClass.getDeclaredConstructor(
                String.class, String.class);

        Class<?> parserClass = module.load(classLoader, "com.bilibili.pegasus.api.a0");
        Method convert = module.declaredMethod(
                parserClass, "k", module.load(classLoader, "okhttp3.e0"));
        responseData = module.declaredField(
                module.load(classLoader, "com.bilibili.okretro.GeneralResponse"), "data");
        feedResponseClass = module.load(
                classLoader, "com.bilibili.pegasus.api.modelv2.PegasusFeedResponse");
        feedItems = module.declaredField(feedResponseClass, "items");
        Class<?> itemClass = module.load(
                classLoader, "com.bilibili.pegasus.api.model.BasicIndexItem");
        itemAdInfo = module.declaredField(itemClass, "adInfo");
        itemIsAd = module.declaredField(itemClass, "isAd");
        itemCardGoto = module.declaredField(itemClass, "cardGoto");
        itemCardType = module.declaredField(itemClass, "cardType");
        itemIsAdCard = module.declaredMethod(itemClass, "isAdCard");
        Class<?> adInfoClass = module.load(
                classLoader, "com.bilibili.adcommon.basic.model.FeedAdInfo");
        adInfoIsAd = module.declaredMethod(adInfoClass, "isAd");
        adInfoCreativeId = module.declaredMethod(adInfoClass, "getCreativeId");
        adInfoNatureAd = module.declaredMethod(adInfoClass, "getNatureAd");
        bannerClass = module.load(classLoader, "com.bilibili.pegasus.api.modelv2.a");
        bannerItems = module.declaredField(bannerClass, "b");
        bannerAd = module.declaredField(module.load(
                classLoader, "com.bilibili.pegasus.api.modelv2.BannerItemV2"), "adBanner");

        // 55 code units: too large to be inlined into the converter bridge.
        module.addHook("domestic feed ad filter", convert, chain -> {
            Object response = chain.proceed();
            if (response != null && module.isOn(Setting.DOMESTIC_FEED)) {
                try {
                    filterAds(response);
                } catch (Throwable throwable) {
                    if (HookApi.shouldSample(filterFailures.incrementAndGet(), 3, 50)) {
                        module.error("domestic feed ad filter failed; items kept", throwable);
                    }
                }
            }
            return response;
        });
        restHub.addQuerySigner(this::sign);
    }

    private Object sign(Object interceptor, Map<String, String> parameters) throws Throwable {
        if (interceptor == null || interceptor.getClass() != feedInterceptorClass
                || !module.isOn(Setting.DOMESTIC_FEED) || parameters == null) {
            return null;
        }
        TreeMap<String, String> query = new TreeMap<>(parameters);
        query.put("mobi_app", MOBI_APP);
        query.put("appkey", APP_KEY);
        String encoded = (String) module.invoke(encodeQuery, null, query);
        if (encoded == null) {
            return null;
        }
        MessageDigest md5 = MessageDigest.getInstance("MD5");
        byte[] digest = md5.digest((encoded + APP_SECRET).getBytes(StandardCharsets.UTF_8));
        char[] sign = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            sign[i * 2] = HEX[(digest[i] >> 4) & 0xf];
            sign[i * 2 + 1] = HEX[digest[i] & 0xf];
        }
        return signedQueryConstructor.newInstance(encoded, new String(sign));
    }

    @SuppressWarnings("unchecked")
    private void filterAds(Object response) throws Throwable {
        Object data = responseData.get(response);
        if (!feedResponseClass.isInstance(data)) {
            return;
        }
        List<Object> items = (List<Object>) feedItems.get(data);
        if (items == null || items.isEmpty()) {
            return;
        }
        // Decide everything first so a failure leaves the host's list untouched.
        List<Object> kept = new ArrayList<>(items.size());
        List<Object> adSlots = new ArrayList<>();
        Map<Object, List<Object>> trimmedBanners = new IdentityHashMap<>();
        StringBuilder droppedTypes = module.isVerboseLoggingEnabled() ? new StringBuilder() : null;
        for (Object item : items) {
            if (isAd(item)) {
                if (droppedTypes != null) {
                    droppedTypes.append(' ').append(itemCardGoto.get(item))
                            .append('/').append(itemCardType.get(item));
                }
                continue;
            }
            if (bannerClass.isInstance(item)) {
                List<Object> banners = (List<Object>) bannerItems.get(item);
                if (banners != null) {
                    List<Object> keptBanners = new ArrayList<>(banners.size());
                    for (Object banner : banners) {
                        if (banner != null && bannerAd.get(banner) == null) {
                            keptBanners.add(banner);
                        }
                    }
                    if (keptBanners.isEmpty()) {
                        continue;
                    }
                    if (keptBanners.size() != banners.size()) {
                        trimmedBanners.put(item, keptBanners);
                    }
                }
            } else if (itemAdInfo.get(item) != null) {
                // An ad slot the server left unfilled: an ordinary video carrying CM reporting.
                adSlots.add(item);
            }
            kept.add(item);
        }
        for (Object item : adSlots) {
            itemAdInfo.set(item, null);
        }
        for (Map.Entry<Object, List<Object>> entry : trimmedBanners.entrySet()) {
            bannerItems.set(entry.getKey(), entry.getValue());
        }
        int dropped = items.size() - kept.size();
        if (dropped > 0) {
            items.clear();
            items.addAll(kept);
        }
        if (droppedTypes != null && droppedTypes.length() > 0) {
            module.debug("domestic feed ad cards dropped:" + droppedTypes);
        }
        if ((dropped > 0 || !trimmedBanners.isEmpty())
                && HookApi.shouldSample(filterSequence.incrementAndGet(), 5, 50)) {
            module.info("domestic feed ads skipped: cards=" + dropped
                    + " bannerCards=" + trimmedBanners.size()
                    + " adSlotsCleared=" + adSlots.size() + " kept=" + kept.size());
        }
    }

    private boolean isAd(Object item) throws Throwable {
        if (item == null) {
            return false;
        }
        if (itemIsAd.getBoolean(item) || (Boolean) module.invoke(itemIsAdCard, item)) {
            return true;
        }
        Object adInfo = itemAdInfo.get(item);
        return adInfo != null && ((Boolean) module.invoke(adInfoIsAd, adInfo)
                || ((Number) module.invoke(adInfoCreativeId, adInfo)).longValue() != 0
                || ((Number) module.invoke(adInfoNatureAd, adInfo)).intValue() == 1);
    }
}

package com.xjw.bilifix.in.feature.article;

import static com.xjw.bilifix.in.core.ModuleConstants.PROJECT_NEW_ISSUE_URL;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.Setting;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/** Owns the native article-image bridge and viewer integration. */
final class ArticleImagePreview {
    private static final String IMAGE_BRIDGE_NAME = "BiliFixBridge";
    private static final int MAX_IMAGE_BRIDGE_JSON_LENGTH = 256 * 1024;
    private static final int MAX_IMAGE_PREVIEW_COUNT = 128;
    private static final int MAX_ARTICLE_URL_LENGTH = 512;

    private final HookApi module;
    private final PageAccess pageAccess;
    private final Set<WebView> preparedBridges = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile Method columnWebViewGetBiliWebView;
    private volatile Method biliWebViewGetInnerView;
    private volatile Constructor<?> imageDataConstructor;
    private volatile Field imageDataUrl;
    private volatile Field imageDataWidth;
    private volatile Field imageDataHeight;
    private volatile Field imageDataSize;
    private volatile Field imageDataOriginWidth;
    private volatile Field imageDataOriginHeight;
    private volatile Constructor<?> nativeImageViewerConstructor;
    private volatile Method nativeImageViewerOpen;

    ArticleImagePreview(HookApi module, PageAccess pageAccess) {
        this.module = module;
        this.pageAccess = pageAccess;
    }

    void configureWebViewAccess(Method getBiliWebView, Method getInnerView) {
        columnWebViewGetBiliWebView = getBiliWebView;
        biliWebViewGetInnerView = getInnerView;
    }

    void install(ClassLoader classLoader) {
        module.installGroup("native column image viewer", () -> {
            Class<?> imageDataClass = module.load(classLoader,
                    "com.bilibili.moduleservice.base.ImageData");
            Class<?> imageViewerClass = module.load(classLoader,
                    "com.bilibili.column.ui.detail.image.f");
            Constructor<?> dataConstructor = imageDataClass.getConstructor();
            Constructor<?> viewerConstructor = imageViewerClass.getConstructor();
            Method viewerOpen = module.declaredMethod(imageViewerClass,
                    "a", Context.class, List.class, int.class);

            imageDataConstructor = dataConstructor;
            imageDataUrl = module.declaredField(imageDataClass, "url");
            imageDataWidth = module.declaredField(imageDataClass, "width");
            imageDataHeight = module.declaredField(imageDataClass, "height");
            imageDataSize = module.declaredField(imageDataClass, "size");
            imageDataOriginWidth = module.declaredField(imageDataClass, "originWidth");
            imageDataOriginHeight = module.declaredField(imageDataClass, "originheight");
            nativeImageViewerConstructor = viewerConstructor;
            nativeImageViewerOpen = viewerOpen;
            module.info("native image viewer resolved: delegate="
                    + imageViewerClass.getName() + " method=" + viewerOpen);
        });
    }

    boolean prepareBeforeLoad(
            Activity activity,
            Object columnWebView,
            String loadUrl,
            String source) throws Throwable {
        Object biliWebView = columnWebView == null ? null
                : module.invoke(columnWebViewGetBiliWebView, columnWebView);
        Object innerView = biliWebView == null ? null
                : module.invoke(biliWebViewGetInnerView, biliWebView);
        if (!(innerView instanceof WebView)) {
            module.warn("pre-load image bridge found unsupported inner WebView: source="
                    + source + " class=" + (innerView == null
                    ? "null" : innerView.getClass().getName()));
            return false;
        }

        WebView webView = (WebView) innerView;
        long urlCvid = parseArticleCvidFromLoadUrl(loadUrl);
        long activeCvid = pageAccess.getCvid(activity);
        long expectedCvid = urlCvid > 0L ? urlCvid : activeCvid;
        boolean articleEnabled = module.isOn(Setting.ARTICLE_FIX);
        boolean nativeReady = isNativeImageViewerReady();
        boolean imagePreviewEnabled = articleEnabled && nativeReady;
        if (!articleEnabled) {
            try {
                webView.removeJavascriptInterface(IMAGE_BRIDGE_NAME);
            } catch (Throwable throwable) {
                module.debug("image bridge removal failed: " + throwable);
            }
            preparedBridges.remove(webView);
            module.info("pre-load image bridge disabled: source=" + source
                    + " cvid=" + expectedCvid
                    + " articleFix=false"
                    + " imagePreview=false"
                    + " nativeReady=" + nativeReady);
            return false;
        }
        try {
            webView.addJavascriptInterface(
                    new ArticleImageBridge(this, activity, webView, expectedCvid),
                    IMAGE_BRIDGE_NAME);
            preparedBridges.add(webView);
            module.info("pre-load image bridge attached: source=" + source
                    + " cvid=" + expectedCvid
                    + " urlCvid=" + urlCvid
                    + " activeCvid=" + activeCvid
                    + " mainThread=" + (Looper.myLooper() == Looper.getMainLooper())
                    + " name=" + IMAGE_BRIDGE_NAME
                    + " imagePreview=" + imagePreviewEnabled
                    + " target=" + HookApi.urlForLog(loadUrl));
            return true;
        } catch (Throwable throwable) {
            preparedBridges.remove(webView);
            module.error("pre-load image bridge attachment failed: source=" + source
                    + " cvid=" + expectedCvid, throwable);
            return false;
        }
    }

    boolean isPrepared(WebView webView, long cvid) {
        boolean prepared = preparedBridges.contains(webView);
        boolean enabled = module.isOn(Setting.ARTICLE_FIX);
        boolean nativeReady = isNativeImageViewerReady();
        module.debug("image bridge state at renderer injection: cvid=" + cvid
                + " prepared=" + prepared
                + " enabled=" + enabled
                + " nativeReady=" + nativeReady);
        return prepared && enabled && nativeReady;
    }

    private static long parseArticleCvidFromLoadUrl(String loadUrl) {
        if (loadUrl == null || loadUrl.isEmpty()) {
            return 0L;
        }
        try {
            Uri uri = Uri.parse(loadUrl);
            String path = uri.getPath();
            if (path != null && (path.startsWith("/read/native")
                    || path.startsWith("/read/mobile"))) {
                return ArticleHooks.parsePositiveLong(uri.getQueryParameter("id"));
            }
            if (path != null && path.startsWith("/read/cv")) {
                String segment = uri.getLastPathSegment();
                if (segment != null && segment.startsWith("cv")) {
                    return ArticleHooks.parsePositiveLong(segment.substring(2));
                }
            }
        } catch (Throwable ignored) {
            // The caller will retain the live activity cvid as the expected value.
        }
        return 0L;
    }

    private boolean isNativeImageViewerReady() {
        // Resolved last.
        return nativeImageViewerOpen != null;
    }

    private void handleImagePreviewRequest(
            Activity activity,
            WebView webView,
            long expectedCvid,
            String imagesJson,
            int requestedIndex) {
        int jsonLength = imagesJson == null ? 0 : imagesJson.length();
        module.debug("image preview requested: cvid=" + expectedCvid
                + " requestedIndex=" + requestedIndex
                + " jsonLength=" + jsonLength);
        if (!module.isOn(Setting.ARTICLE_FIX)) {
            module.info("image preview ignored by setting: cvid=" + expectedCvid);
            return;
        }
        if (activity == null || webView == null || imagesJson == null
                || imagesJson.isEmpty()
                || imagesJson.length() > MAX_IMAGE_BRIDGE_JSON_LENGTH) {
            module.warn("image preview rejected: cvid=" + expectedCvid
                    + " activity=" + activity + " webView=" + webView
                    + " jsonLength=" + jsonLength);
            return;
        }
        mainHandler.post(() -> openNativeImageViewer(
                activity, webView, expectedCvid, imagesJson, requestedIndex));
    }

    private void openNativeImageViewer(
            Activity activity,
            WebView webView,
            long expectedCvid,
            String imagesJson,
            int requestedIndex) {
        try {
            if (!isNativeImageViewerReady()) {
                module.warn("image preview unavailable: native viewer was not resolved");
                return;
            }
            if (activity.isFinishing() || activity.isDestroyed()) {
                module.debug("image preview skipped for dead activity: cvid=" + expectedCvid);
                return;
            }
            long activeCvid = pageAccess.getCvid(activity);
            String pageUrl = webView.getUrl();
            boolean staleCvid = activeCvid <= 0L
                    || (expectedCvid > 0L && activeCvid != expectedCvid);
            if (staleCvid || !pageAccess.isTrustedArticleUrl(pageUrl)) {
                module.warn("image preview rejected for stale or untrusted page: expectedCvid="
                        + expectedCvid + " activeCvid=" + activeCvid
                        + " page=" + HookApi.urlForLog(pageUrl));
                return;
            }

            JSONArray sourceImages = new JSONArray(imagesJson);
            // Long articles open a window of images around the tapped one.
            int first = Math.max(0, Math.min(requestedIndex - MAX_IMAGE_PREVIEW_COUNT / 2,
                    sourceImages.length() - MAX_IMAGE_PREVIEW_COUNT));
            int last = Math.min(sourceImages.length(), first + MAX_IMAGE_PREVIEW_COUNT);
            ArrayList<Object> imageData = new ArrayList<>(last - first);
            int selectedIndex = -1;
            for (int sourceIndex = first; sourceIndex < last; sourceIndex++) {
                JSONObject source = sourceImages.optJSONObject(sourceIndex);
                if (source == null) {
                    continue;
                }
                String url = normalizeImageUrl(source.optString("url", null));
                if (url == null) {
                    module.debug("image preview skipped invalid URL at sourceIndex=" + sourceIndex);
                    continue;
                }
                Object data = imageDataConstructor.newInstance();
                int width = clampImageDimension(source.optInt("width", 0));
                int height = clampImageDimension(source.optInt("height", 0));
                imageDataUrl.set(data, url);
                imageDataWidth.setInt(data, width);
                imageDataHeight.setInt(data, height);
                imageDataSize.setLong(data, 0L);
                imageDataOriginWidth.setInt(data, 0);
                imageDataOriginHeight.setInt(data, 0);
                if (sourceIndex == requestedIndex) {
                    selectedIndex = imageData.size();
                }
                imageData.add(data);
            }
            if (imageData.isEmpty()) {
                module.warn("image preview rejected: no valid images, cvid=" + expectedCvid);
                return;
            }
            if (selectedIndex < 0) {
                selectedIndex = Math.max(0,
                        Math.min(requestedIndex - first, imageData.size() - 1));
            }

            module.invoke(nativeImageViewerOpen, nativeImageViewerConstructor.newInstance(),
                    activity, imageData, selectedIndex);
            module.info("native image viewer opened: cvid=" + activeCvid
                    + " expectedCvid=" + expectedCvid
                    + " images=" + imageData.size()
                    + " selectedIndex=" + selectedIndex);
        } catch (Throwable throwable) {
            module.error("native image viewer launch failed: cvid=" + expectedCvid
                    + " requestedIndex=" + requestedIndex, throwable);
        }
    }

    private void handleArticleIssueReport(
            Activity activity,
            WebView webView,
            long expectedCvid,
            String requestedArticleUrl) {
        mainHandler.post(() -> copyLinkAndOpenIssue(
                activity, webView, expectedCvid, requestedArticleUrl));
    }

    private void copyLinkAndOpenIssue(
            Activity activity,
            WebView webView,
            long expectedCvid,
            String requestedArticleUrl) {
        try {
            if (!module.isOn(Setting.ARTICLE_FIX) || activity == null || webView == null
                    || activity.isFinishing() || activity.isDestroyed()) {
                module.warn("article feedback rejected: cvid=" + expectedCvid
                        + " articleFix=" + module.isOn(Setting.ARTICLE_FIX));
                return;
            }
            long activeCvid = pageAccess.getCvid(activity);
            String pageUrl = webView.getUrl();
            String articleUrl = normalizeArticleUrl(requestedArticleUrl);
            boolean staleCvid = activeCvid <= 0L
                    || (expectedCvid > 0L && activeCvid != expectedCvid);
            if (staleCvid || !pageAccess.isTrustedArticleUrl(pageUrl)
                    || articleUrl == null) {
                module.warn("article feedback rejected for stale or untrusted page: expectedCvid="
                        + expectedCvid + " activeCvid=" + activeCvid
                        + " page=" + HookApi.urlForLog(pageUrl)
                        + " report=" + HookApi.urlForLog(requestedArticleUrl));
                return;
            }

            ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                    Context.CLIPBOARD_SERVICE);
            if (clipboard == null) {
                module.warn("article feedback could not access clipboard: cvid=" + activeCvid);
                Toast.makeText(activity, "无法复制专栏链接", Toast.LENGTH_SHORT).show();
                return;
            }
            clipboard.setPrimaryClip(ClipData.newPlainText("BiliFix专栏链接", articleUrl));

            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(PROJECT_NEW_ISSUE_URL))
                    .addCategory(Intent.CATEGORY_BROWSABLE);
            try {
                activity.startActivity(intent);
                Toast.makeText(activity, "专栏链接已复制", Toast.LENGTH_SHORT).show();
                module.info("article feedback opened: cvid=" + activeCvid
                        + " article=" + HookApi.urlForLog(articleUrl));
            } catch (Throwable throwable) {
                Toast.makeText(activity, "链接已复制，请前往GitHub反馈",
                        Toast.LENGTH_SHORT).show();
                module.error("article feedback page launch failed: cvid=" + activeCvid,
                        throwable);
            }
        } catch (Throwable throwable) {
            module.error("article feedback failed: cvid=" + expectedCvid, throwable);
        }
    }

    private static String normalizeArticleUrl(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_ARTICLE_URL_LENGTH) {
            return null;
        }
        try {
            Uri uri = Uri.parse(value);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            String path = uri.getPath();
            boolean web = "http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme);
            boolean bilibili = "www.bilibili.com".equalsIgnoreCase(host)
                    || "m.bilibili.com".equalsIgnoreCase(host);
            if (!web || !bilibili || path == null
                    || !(path.startsWith("/read/cv") || path.startsWith("/opus/"))) {
                return null;
            }
            return uri.buildUpon().scheme("https").build().toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int clampImageDimension(int value) {
        return Math.max(0, Math.min(value, 100_000));
    }

    private static String normalizeImageUrl(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            Uri uri = Uri.parse(value);
            String scheme = uri.getScheme();
            if (!("http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getHost().isEmpty()) {
                return null;
            }
            if ("http".equalsIgnoreCase(scheme)) {
                return uri.buildUpon().scheme("https").build().toString();
            }
            return uri.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static final class ArticleImageBridge {
        private final WeakReference<ArticleImagePreview> previewReference;
        private final WeakReference<Activity> activityReference;
        private final WeakReference<WebView> webViewReference;
        private final long cvid;

        ArticleImageBridge(
                ArticleImagePreview preview,
                Activity activity,
                WebView webView,
                long cvid) {
            previewReference = new WeakReference<>(preview);
            activityReference = new WeakReference<>(activity);
            webViewReference = new WeakReference<>(webView);
            this.cvid = cvid;
        }

        @JavascriptInterface
        public void openImages(String imagesJson, int index) {
            ArticleImagePreview preview = previewReference.get();
            if (preview == null) {
                return;
            }
            preview.handleImagePreviewRequest(
                    activityReference.get(), webViewReference.get(), cvid, imagesJson, index);
        }

        @JavascriptInterface
        public void reportArticleIssue(String articleUrl) {
            ArticleImagePreview preview = previewReference.get();
            if (preview == null) {
                return;
            }
            preview.handleArticleIssueReport(
                    activityReference.get(), webViewReference.get(), cvid, articleUrl);
        }
    }

    interface PageAccess {
        long getCvid(Activity activity) throws Throwable;

        boolean isTrustedArticleUrl(String url);
    }

}

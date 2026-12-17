package com.xjw.bilifix.in.feature.settings;

import static com.xjw.bilifix.in.core.ModuleConstants.PROJECT_URL;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Xml;

import com.xjw.bilifix.in.BuildConfig;
import com.xjw.bilifix.in.core.HookApi;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds the newest white-build release on GitHub, ignoring the b6 line for the new host. */
final class UpdateChecker {
    // White builds are tagged "<versionCode>-<versionName>"; b6 tags carry unrelated codes.
    private static final Pattern WHITE_TAG = Pattern.compile("(\\d{1,9})-(\\d+(?:\\.\\d+)+)");
    // The releases feed is not subject to the REST API's 60 requests per hour limit.
    private static final String FEED_URL = PROJECT_URL + "/releases.atom";
    private static final int TIMEOUT_MS = 8000;
    private static final int MAX_FEED_BYTES = 512 * 1024;
    private static final long CACHE_MS = 10 * 60 * 1000L;

    static final class Release {
        final int versionCode;
        final String versionName;
        final String tag;
        final String notesHtml;

        Release(int versionCode, String versionName, String tag, String notesHtml) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.tag = tag;
            this.notesHtml = notesHtml;
        }

        boolean isNewer() {
            return versionCode > BuildConfig.VERSION_CODE;
        }

        /** The asset name the CI gives white builds. */
        String apkUrl() {
            return PROJECT_URL + "/releases/download/" + Uri.encode(tag)
                    + "/BiliFix-White-" + versionName + "-" + versionCode + ".apk";
        }
    }

    /** Runs on the main thread; latest is null when no white release was found. */
    interface Callback {
        void onResult(Release latest, Throwable failure);
    }

    private final HookApi module;
    private final List<Callback> waiting = new ArrayList<>();
    private Handler mainHandler;
    private boolean running;
    private long cachedAt;
    private Release cached;

    UpdateChecker(HookApi module) {
        this.module = module;
    }

    synchronized void check(boolean allowCached, Callback callback) {
        if (mainHandler == null) {
            mainHandler = new Handler(Looper.getMainLooper());
        }
        if (allowCached && cachedAt != 0
                && SystemClock.elapsedRealtime() - cachedAt < CACHE_MS) {
            Release release = cached;
            mainHandler.post(() -> callback.onResult(release, null));
            return;
        }
        waiting.add(callback);
        if (running) {
            return;
        }
        running = true;
        Thread thread = new Thread(this::run, "BiliFix-UpdateCheck");
        thread.setDaemon(true);
        thread.start();
    }

    private void run() {
        Release latest = null;
        Throwable failure = null;
        try {
            latest = fetchLatest();
        } catch (Throwable throwable) {
            failure = throwable;
        }
        List<Callback> callbacks;
        synchronized (this) {
            if (failure == null) {
                cached = latest;
                cachedAt = SystemClock.elapsedRealtime();
            }
            callbacks = new ArrayList<>(waiting);
            waiting.clear();
            running = false;
        }
        if (failure != null) {
            module.warn("update check failed: " + failure);
        } else {
            module.info("update check finished: current=" + BuildConfig.VERSION_CODE
                    + " latest=" + (latest != null ? latest.tag : "none"));
        }
        Release release = latest;
        Throwable error = failure;
        mainHandler.post(() -> {
            for (Callback callback : callbacks) {
                callback.onResult(release, error);
            }
        });
    }

    private static Release fetchLatest() throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(FEED_URL).openConnection();
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setRequestProperty("User-Agent", "BiliFix/" + BuildConfig.VERSION_NAME);
        try {
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + status);
            }
            try (InputStream input = connection.getInputStream()) {
                return parseLatest(readLimited(input));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] readLimited(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(32 * 1024);
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (output.size() + read > MAX_FEED_BYTES) {
                throw new IOException("release feed larger than " + MAX_FEED_BYTES + " bytes");
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static Release parseLatest(byte[] feed) throws Exception {
        XmlPullParser parser = Xml.newPullParser();
        parser.setInput(new ByteArrayInputStream(feed), "UTF-8");
        Release best = null;
        boolean inEntry = false;
        String link = null;
        String notes = null;
        for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT;
                event = parser.next()) {
            if (event == XmlPullParser.START_TAG) {
                String name = parser.getName();
                if ("entry".equals(name)) {
                    inEntry = true;
                    link = null;
                    notes = null;
                } else if (inEntry && "link".equals(name) && link == null) {
                    link = parser.getAttributeValue(null, "href");
                } else if (inEntry && "content".equals(name)) {
                    notes = parser.nextText();
                }
            } else if (event == XmlPullParser.END_TAG && "entry".equals(parser.getName())) {
                inEntry = false;
                Release release = toRelease(link, notes);
                if (release != null && (best == null || release.versionCode > best.versionCode)) {
                    best = release;
                }
            }
        }
        return best;
    }

    private static Release toRelease(String link, String notes) {
        if (link == null) {
            return null;
        }
        String tag = Uri.decode(link.substring(link.lastIndexOf('/') + 1));
        Matcher matcher = WHITE_TAG.matcher(tag);
        if (!matcher.matches()) {
            return null;
        }
        return new Release(Integer.parseInt(matcher.group(1)), matcher.group(2), tag,
                notes != null ? notes : "");
    }
}

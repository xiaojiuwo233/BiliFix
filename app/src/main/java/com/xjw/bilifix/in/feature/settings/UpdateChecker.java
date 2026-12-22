package com.xjw.bilifix.in.feature.settings;

import static com.xjw.bilifix.in.core.ModuleConstants.MODULE_PACKAGE;
import static com.xjw.bilifix.in.core.ModuleConstants.PROJECT_URL;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Xml;

import com.xjw.bilifix.in.BuildConfig;
import com.xjw.bilifix.in.core.HookApi;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Checks white builds on GitHub, with the LSPosed module repository as a second source. */
final class UpdateChecker {
    // White builds are tagged "<versionCode>-<versionName>"; b6 tags carry unrelated codes.
    private static final Pattern WHITE_TAG = Pattern.compile("(\\d{1,9})-(\\d+(?:\\.\\d+)+)");
    private static final String MODULE_URL = "https://modules.lsposed.org/module/" + MODULE_PACKAGE;
    private static final int TIMEOUT_MS = 4000;
    private static final int MAX_FEED_BYTES = 512 * 1024;
    private static final long CACHE_MS = 10 * 60 * 1000L;
    private static final long RETRY_MS = 60_000L;

    static final class Release {
        final int versionCode;
        final String versionName;
        final String tag;
        final String notesHtml;
        final boolean fromRepo;

        Release(int versionCode, String versionName, String tag, String notesHtml, boolean fromRepo) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.tag = tag;
            this.notesHtml = notesHtml;
            this.fromRepo = fromRepo;
        }

        boolean isNewer() {
            return versionCode > BuildConfig.VERSION_CODE;
        }

        String apkUrl() {
            if (fromRepo) {
                // Let the repository serve a fresh signed link without going back through GitHub.
                return MODULE_URL + "/#releases";
            }
            return PROJECT_URL + "/releases/download/" + Uri.encode(tag)
                    + "/BiliFix-White-" + versionName + "-" + versionCode + ".apk";
        }
    }

    /** Runs on the main thread with either a white release or the last failure. */
    interface Callback {
        void onResult(Release latest, Throwable failure) throws Throwable;
    }

    private final HookApi module;
    private final Source github = new Source("GitHub", PROJECT_URL + "/releases.atom");
    private final Source repo = new Source("LSPosed", MODULE_URL + ".json");
    private long preferRepoUntil;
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
            deliver(List.of(callback), cached, null);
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
        boolean repoFirst = SystemClock.elapsedRealtime() < preferRepoUntil;
        Source[] order = repoFirst ? new Source[]{repo, github} : new Source[]{github, repo};
        for (Source source : order) {
            try {
                byte[] data = source.read();
                latest = source == github ? parseLatest(data) : parseRepo(data);
                if (latest == null) {
                    throw new IOException("no white release");
                }
                if (source == github) {
                    preferRepoUntil = 0;
                } else if (!repoFirst) {
                    preferRepoUntil = SystemClock.elapsedRealtime() + RETRY_MS;
                }
                failure = null;
                break;
            } catch (Throwable error) {
                failure = error;
                module.warn("update check failed: source=" + source.name
                        + (source.status > 0 ? " HTTP " + source.status : "")
                        + " " + error.getClass().getSimpleName());
                if (!(error instanceof Exception)) {
                    break;
                }
            }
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
        if (failure == null) {
            module.info("update check finished: current=" + BuildConfig.VERSION_CODE
                    + " latest=" + latest.tag + " source=" + (latest.fromRepo ? repo : github).name);
        }
        deliver(callbacks, latest, failure);
    }

    private void deliver(List<Callback> callbacks, Release latest, Throwable failure) {
        mainHandler.post(() -> {
            for (Callback callback : callbacks) {
                try {
                    callback.onResult(latest, failure);
                } catch (Throwable throwable) {
                    module.error("showing the update result failed", throwable);
                }
            }
        });
    }

    /** Accessed only by the single check thread. */
    private static final class Source {
        final String name;
        final String url;
        private long limitedUntil;
        private int status;

        Source(String name, String url) {
            this.name = name;
            this.url = url;
        }

        byte[] read() throws IOException {
            if (SystemClock.elapsedRealtime() < limitedUntil) {
                throw new IOException("rate limited");
            }
            status = 0;
            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", "BiliFix/" + BuildConfig.VERSION_NAME);
            try {
                status = connection.getResponseCode();
                if (status == 429) {
                    int seconds = connection.getHeaderFieldInt("Retry-After", 60);
                    limitedUntil = SystemClock.elapsedRealtime() + Math.max(1, seconds) * 1000L;
                }
                if (status != HttpURLConnection.HTTP_OK) {
                    throw new IOException("HTTP " + status);
                }
                try (InputStream input = connection.getInputStream()) {
                    return readLimited(input);
                }
            } finally {
                connection.disconnect();
            }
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

    private static Release parseLatest(byte[] feed) throws IOException, XmlPullParserException {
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
                if (link == null) {
                    continue;
                }
                String tag = Uri.decode(link.substring(link.lastIndexOf('/') + 1));
                Release release = toRelease(tag, notes, false);
                if (release != null && (best == null || release.versionCode > best.versionCode)) {
                    best = release;
                }
            }
        }
        return best;
    }

    private static Release parseRepo(byte[] data) throws JSONException {
        JSONObject module = new JSONObject(new String(data, StandardCharsets.UTF_8));
        if (!MODULE_PACKAGE.equals(module.getString("name"))) {
            return null;
        }
        String tag = module.getString("latestRelease");
        JSONArray releases = module.getJSONArray("releases");
        for (int i = 0; i < releases.length(); i++) {
            JSONObject release = releases.getJSONObject(i);
            if (tag.equals(release.getString("tagName"))
                    && !release.getBoolean("isDraft") && !release.getBoolean("isPrerelease")) {
                return toRelease(tag, release.optString("descriptionHTML"), true);
            }
        }
        return null;
    }

    private static Release toRelease(String tag, String notes, boolean fromRepo) {
        Matcher matcher = WHITE_TAG.matcher(tag);
        if (!matcher.matches()) {
            return null;
        }
        return new Release(Integer.parseInt(matcher.group(1)), matcher.group(2), tag,
                notes != null ? notes : "", fromRepo);
    }
}

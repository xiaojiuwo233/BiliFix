package com.xjw.bilifix.in.feature.settings;

import static com.xjw.bilifix.in.core.ModuleConstants.TARGET_PACKAGE;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.util.Xml;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.Setting;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/** Owns the switch states, their storage and their sync between the host's processes. */
public final class SettingsManager {
    private static final String FILE = "bilifix_in_settings";
    private static final String CHANGED_ACTION = TARGET_PACKAGE + ".BILIFIX_SETTINGS_CHANGED";

    private final HookApi module;
    private final Runnable changeListener;
    private SettingsUiHooks uiHooks;
    // One bit per Setting, all off by default. Only the main thread writes it.
    private volatile long state;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            apply(read(intent::getBooleanExtra, state), "broadcast");
        }
    };

    public SettingsManager(HookApi module, Runnable changeListener) {
        this.module = module;
        this.changeListener = changeListener;
    }

    public boolean isOn(Setting setting) {
        return (state & bit(setting)) != 0;
    }

    /** Reads the settings file directly: hooks are installed before the app has a Context. */
    public void preload(ApplicationInfo application) {
        File file = new File(application.dataDir, "shared_prefs/" + FILE + ".xml");
        if (file.isFile()) {
            try (InputStream input = new FileInputStream(file)) {
                state = read(parse(input)::getOrDefault, 0);
            } catch (Throwable throwable) {
                module.error("settings preload failed; all off until the app starts", throwable);
            }
        }
        module.info("settings preloaded: on=" + switchesOn());
    }

    /** Takes over once the Application exists: exact values, and changes from other processes. */
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    public void attach(Context application) {
        IntentFilter filter = new IntentFilter(CHANGED_ACTION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            application.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            application.registerReceiver(receiver, filter);
        }
        apply(read(preferences(application)::getBoolean, 0), "shared-preferences");
    }

    public void installUiHooks(ClassLoader classLoader) {
        if (!module.hostVersion().isIncompatible()) {
            new SettingsDeepLinkHooks(module).install(classLoader);
        }
        uiHooks = new SettingsUiHooks(module, this);
        uiHooks.install(classLoader);
    }

    /** Needs {@link #installUiHooks}: both share the update checker and its dialog. */
    public void installStartupUpdateCheck(ClassLoader classLoader)
            throws ReflectiveOperationException {
        uiHooks.installStartupUpdateCheck(classLoader);
    }

    /** Saves a switch and tells the other processes; returns whether it took effect here. */
    boolean set(Context context, Setting setting, boolean on) {
        try {
            SharedPreferences preferences = preferences(context);
            preferences.edit().putBoolean(setting.key, on).apply();
            apply(read(preferences::getBoolean, 0), "settings-page");
            Intent update = new Intent(CHANGED_ACTION).setPackage(TARGET_PACKAGE);
            for (Setting each : Setting.values()) {
                update.putExtra(each.key, isOn(each));
            }
            context.sendBroadcast(update);
        } catch (Throwable throwable) {
            module.error("saving a setting failed: " + setting + "=" + on, throwable);
        }
        return isOn(setting) == on;
    }

    List<Setting> switchesOn() {
        List<Setting> on = new ArrayList<>();
        for (Setting setting : Setting.values()) {
            if (isOn(setting)) {
                on.add(setting);
            }
        }
        return on;
    }

    private void apply(long next, String source) {
        if (next == state) {
            return;
        }
        state = next;
        module.info("settings changed: source=" + source + " on=" + switchesOn());
        changeListener.run();
    }

    private static long bit(Setting setting) {
        return 1L << setting.ordinal();
    }

    /** Collects all switches from a lookup that takes a key and its fallback value. */
    private static long read(BiFunction<String, Boolean, Boolean> source, long fallback) {
        long result = 0;
        for (Setting setting : Setting.values()) {
            if (source.apply(setting.key, (fallback & bit(setting)) != 0)) {
                result |= bit(setting);
            }
        }
        return result;
    }

    private static SharedPreferences preferences(Context context) {
        // The settings activity redirects every preference name to the host's own store.
        return context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    private static Map<String, Boolean> parse(InputStream input) throws Exception {
        Map<String, Boolean> values = new HashMap<>();
        XmlPullParser parser = Xml.newPullParser();
        parser.setInput(input, StandardCharsets.UTF_8.name());
        for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT;
                event = parser.next()) {
            if (event == XmlPullParser.START_TAG && "boolean".equals(parser.getName())) {
                values.put(parser.getAttributeValue(null, "name"),
                        Boolean.parseBoolean(parser.getAttributeValue(null, "value")));
            }
        }
        return values;
    }
}

package com.xjw.bilifix.in.feature.settings;

import static com.xjw.bilifix.in.core.ModuleConstants.TARGET_PACKAGE;

import android.app.Activity;
import android.content.Context;

import com.xjw.bilifix.in.core.HookApi;

/** Builds settings rows out of the host's own preference widgets, in the order they are added. */
final class PreferenceWidgets {
    @FunctionalInterface
    interface SwitchListener {
        /** Returns whether the row may show the new state. */
        boolean onSwitch(Object row, boolean on) throws Throwable;
    }

    @FunctionalInterface
    interface ClickListener {
        void onClick(Object row) throws Throwable;
    }

    final Activity activity;
    private final HookApi module;
    private final Object fragment;

    /** {@code fragment} is a host preference fragment that is being created. */
    PreferenceWidgets(HookApi module, Object fragment) throws Throwable {
        this.module = module;
        this.fragment = fragment;
        this.activity = (Activity) call(fragment, "getActivity");
    }

    /** Replaces the content of the fragment by an empty page. */
    Object newPage() throws Throwable {
        Object page = call(call(fragment, "getPreferenceManager"), "a", Context.class, activity);
        call(fragment, "setPreferenceScreen",
                type("androidx.preference.PreferenceScreen"), page);
        return page;
    }

    Object addCategory(Object page, String title) throws Throwable {
        Object category = create("tv.danmaku.bili.widget.preference.BLPreferenceCategory", title);
        int layout = activity.getResources().getIdentifier(
                "bili_app_layout_preference_category_title", "layout", TARGET_PACKAGE);
        if (layout != 0) {
            call(category, "setLayoutResource", int.class, layout);
        }
        add(page, category);
        return category;
    }

    void addSwitch(Object category, String title, String summary, boolean on,
            SwitchListener listener) throws Throwable {
        Object row = create(
                "com.bilibili.app.preferences.settings2.Settings2SwitchPreference", title);
        setSummary(row, summary);
        call(row, "setChecked", boolean.class, on);
        Class<?> type = type("androidx.preference.Preference$c");
        call(row, "setOnPreferenceChangeListener", type,
                HookApi.implement(type, (proxy, method, args) -> {
                    try {
                        return listener.onSwitch(row, (Boolean) args[1]);
                    } catch (Throwable throwable) {
                        module.error("settings switch failed: " + title, throwable);
                        return false;
                    }
                }));
        add(category, row);
    }

    Object addEntry(Object category, String title, String summary, ClickListener listener)
            throws Throwable {
        Object row = newEntry(title);
        setSummary(row, summary);
        setOnClick(row, listener);
        add(category, row);
        return row;
    }

    Object newEntry(String title) throws Throwable {
        return create("tv.danmaku.bili.widget.preference.BLPreference", title);
    }

    void setOnClick(Object row, ClickListener listener) throws Throwable {
        Class<?> type = type("androidx.preference.Preference$d");
        call(row, "setOnPreferenceClickListener", type,
                HookApi.implement(type, (proxy, method, args) -> {
                    try {
                        listener.onClick(row);
                    } catch (Throwable throwable) {
                        module.error("settings row click failed", throwable);
                    }
                    return true;
                }));
    }

    void add(Object parent, Object row) throws Throwable {
        call(parent, "addPreference", type("androidx.preference.Preference"), row);
    }

    static void setSummary(Object row, String summary) throws Throwable {
        call(row, "setSummary", CharSequence.class, summary);
    }

    static Object call(Object target, String name) throws Throwable {
        return target.getClass().getMethod(name).invoke(target);
    }

    static Object call(Object target, String name, Class<?> type, Object value) throws Throwable {
        return target.getClass().getMethod(name, type).invoke(target, value);
    }

    /** Rows get no key, so the host never stores their state itself. */
    private Object create(String className, String title) throws Throwable {
        Object row = type(className).getConstructor(Context.class).newInstance(activity);
        call(row, "setTitle", CharSequence.class, title);
        return row;
    }

    private Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, true, fragment.getClass().getClassLoader());
    }
}

package com.xjw.bilifix.in.feature.settings;

import static com.xjw.bilifix.in.core.ModuleConstants.PROJECT_MODERN_NOTICE_URL;
import static com.xjw.bilifix.in.core.ModuleConstants.PROJECT_URL;
import static com.xjw.bilifix.in.feature.settings.PreferenceWidgets.call;
import static com.xjw.bilifix.in.feature.settings.PreferenceWidgets.setSummary;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.text.Html;
import android.text.method.LinkMovementMethod;
import android.widget.TextView;
import android.widget.Toast;

import com.xjw.bilifix.in.BuildConfig;
import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.HostVersion;
import com.xjw.bilifix.in.core.Setting;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

/** Adds the BiliFix entry to the host's settings and builds the page behind it. */
final class SettingsUiHooks {
    /** The host page that becomes ours when it is opened with {@link #ARG_PAGE}. */
    static final String PAGE_FRAGMENT = "com.bilibili.app.preferences."
            + "PreferenceAdvancedSetting$AdvancedOtherPrefFragment";
    static final String ARG_PAGE = "bilifix_settings_page";

    private static final String UPDATE_SUMMARY = "从 GitHub 获取新版本";

    private final HookApi module;
    private final SettingsManager settings;
    private final UpdateChecker updateChecker;
    // Main thread only: a second tap while the first check runs would open a second dialog.
    private boolean updateClickPending;
    private boolean checkedOnStart;

    SettingsUiHooks(HookApi module, SettingsManager settings) {
        this.module = module;
        this.settings = settings;
        this.updateChecker = new UpdateChecker(module);
    }

    void install(ClassLoader classLoader) {
        module.installGroup("BiliFix settings entry", () -> installEntry(classLoader));
        if (!module.hostVersion().isIncompatible()) {
            module.installGroup("BiliFix settings page", () -> installPage(classLoader));
        }
    }

    private void installEntry(ClassLoader classLoader) throws Throwable {
        Method onCreatePreferences = module.declaredMethod(module.load(classLoader,
                        "com.bilibili.app.preferences."
                                + "BiliPreferencesActivity$BiliPreferencesFragment"),
                "onCreatePreferences", Bundle.class, String.class);
        module.addHook("BiliPreferencesFragment.onCreatePreferences",
                onCreatePreferences, chain -> {
                    Object result = chain.proceed();
                    PreferenceWidgets widgets =
                            new PreferenceWidgets(module, chain.getThisObject());
                    Object entry = widgets.newEntry("BiliFix");
                    if (module.hostVersion().isIncompatible()) {
                        widgets.setOnClick(entry, row -> showIncompatibleDialog(widgets.activity));
                    } else {
                        call(entry, "setFragment", String.class, PAGE_FRAGMENT);
                        ((Bundle) call(entry, "getExtras")).putBoolean(ARG_PAGE, true);
                    }
                    call(entry, "setOrder", int.class, Integer.MIN_VALUE + 100);
                    widgets.add(call(chain.getThisObject(), "getPreferenceScreen"), entry);
                    return result;
                });
    }

    private void installPage(ClassLoader classLoader) throws Throwable {
        Method onCreatePreferences = module.declaredMethod(
                module.load(classLoader, PAGE_FRAGMENT),
                "onCreatePreferences", Bundle.class, String.class);
        module.addHook("AdvancedOtherPrefFragment.onCreatePreferences",
                onCreatePreferences, chain -> {
                    Object fragment = chain.getThisObject();
                    Bundle arguments = (Bundle) call(fragment, "getArguments");
                    if (arguments == null || !arguments.getBoolean(ARG_PAGE)) {
                        return chain.proceed();
                    }
                    try {
                        buildPage(new PreferenceWidgets(module, fragment));
                    } catch (Throwable throwable) {
                        module.error("BiliFix settings page creation failed", throwable);
                    }
                    return null;
                });
    }

    /** Checks once per process, when the main page opens, and speaks up only for a new version. */
    void installStartupUpdateCheck(ClassLoader classLoader) throws ReflectiveOperationException {
        Method onCreate = module.declaredMethod(
                module.load(classLoader, "tv.danmaku.bili.MainActivityV2"),
                "onCreate", Bundle.class);
        module.addHook("MainActivityV2.onCreate update check", onCreate, chain -> {
            Object result = chain.proceed();
            if (!checkedOnStart && module.isOn(Setting.STARTUP_UPDATE_CHECK)) {
                checkedOnStart = true;
                WeakReference<Activity> main =
                        new WeakReference<>((Activity) chain.getThisObject());
                updateChecker.check(true, (latest, failure) -> {
                    if (failure == null && latest.isNewer()) {
                        showUpdate(main.get(), "BiliFix 有新版本 " + latest.versionName, latest);
                    }
                });
            }
            return result;
        });
    }

    private void buildPage(PreferenceWidgets widgets) throws Throwable {
        Activity activity = widgets.activity;
        Object page = widgets.newPage();
        for (Setting.Group group : Setting.Group.values()) {
            Object category = widgets.addCategory(page, group.title);
            if (group == Setting.Group.ABOUT) {
                addAbout(widgets, category);
            }
            for (Setting setting : Setting.values()) {
                if (setting.group == group) {
                    widgets.addSwitch(category, setting.title, setting.summary,
                            settings.isOn(setting),
                            (row, on) -> onSwitch(activity, row, setting, on));
                }
            }
        }
        module.info("BiliFix settings page created: version=" + BuildConfig.VERSION_NAME
                + " on=" + settings.switchesOn());
    }

    private void addAbout(PreferenceWidgets widgets, Object category) throws Throwable {
        Activity activity = widgets.activity;
        widgets.addEntry(category, "BiliFix " + BuildConfig.VERSION_NAME, "作者：xiaojiuwo233",
                row -> open(activity, PROJECT_URL, "无法打开项目主页"));
        Object update = widgets.addEntry(category, "检查更新", UPDATE_SUMMARY,
                row -> checkUpdate(activity, row));
        remindUpdate(activity, update);
    }

    private boolean onSwitch(Context context, Object row, Setting setting, boolean on) {
        if (on && setting == Setting.PLAYBACK_ROUTE_SWITCH
                && isBiliRoamingReplacingVideoUpos(context)) {
            // The row stays off until the positive button saves the change.
            confirmPlaybackRouteSwitch(context, row);
            return false;
        }
        return settings.set(context, setting, on);
    }

    private static boolean isBiliRoamingReplacingVideoUpos(Context context) {
        try {
            // The settings activity redirects every preference name to the host settings store.
            SharedPreferences roaming = context.getApplicationContext()
                    .getSharedPreferences("biliroaming", Context.MODE_PRIVATE);
            return !"$1".equals(roaming.getString("upos_host", null))
                    && (roaming.getBoolean("force_upos", false)
                    || roaming.getBoolean("block_pcdn", false));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void confirmPlaybackRouteSwitch(Context context, Object row) {
        new AlertDialog.Builder(context)
                .setMessage("检测到哔哩漫游正在替换视频线路：你已自定义 「UPOS 服务器设置」"
                        + "并开启了「应用 UPOS 服务器到所有视频」或「阻止视频通过 PCDN 加载」。\n\n"
                        + "这会导致线路异常，播放可能会更慢！")
                .setNegativeButton("取消", null)
                .setPositiveButton("我知道我在做什么", (dialog, which) -> {
                    if (settings.set(context, Setting.PLAYBACK_ROUTE_SWITCH, true)) {
                        try {
                            call(row, "setChecked", boolean.class, true);
                        } catch (Throwable throwable) {
                            module.error("playback route switch refresh failed", throwable);
                        }
                    }
                })
                .show();
    }

    private void remindUpdate(Context context, Object row) {
        Context application = context.getApplicationContext();
        WeakReference<Object> rowRef = new WeakReference<>(row);
        updateChecker.check(true, (latest, failure) -> {
            if (failure != null) {
                return;
            }
            showResult(rowRef.get(), latest);
            if (latest.isNewer()) {
                Toast.makeText(application, "BiliFix 有新版本 " + latest.versionName
                        + "，可在「关于」中检查更新", Toast.LENGTH_LONG).show();
            }
        });
    }

    private void checkUpdate(Activity activity, Object row) throws Throwable {
        if (updateClickPending) {
            return;
        }
        // The page may be gone by the time the check returns.
        Context application = activity.getApplicationContext();
        WeakReference<Activity> activityRef = new WeakReference<>(activity);
        WeakReference<Object> rowRef = new WeakReference<>(row);
        setSummary(row, "正在检查…");
        updateClickPending = true;
        updateChecker.check(false, (latest, failure) -> {
            updateClickPending = false;
            showResult(rowRef.get(), latest);
            if (failure != null) {
                Toast.makeText(application, "检查更新失败，请稍后再试", Toast.LENGTH_SHORT).show();
            } else if (!latest.isNewer()) {
                Toast.makeText(application, "已是最新版本", Toast.LENGTH_SHORT).show();
            } else {
                showUpdate(activityRef.get(), "BiliFix " + latest.versionName, latest);
            }
        });
    }

    /** Puts a check result on the update row, or its usual text when the check failed. */
    private static void showResult(Object row, UpdateChecker.Release latest) throws Throwable {
        if (row != null) {
            setSummary(row, latest == null ? UPDATE_SUMMARY
                    : latest.isNewer() ? "发现新版本 " + latest.versionName : "已是最新版本");
        }
    }

    private void showUpdate(Activity activity, String title, UpdateChecker.Release latest) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        // Every release opens with a line for 6.x users; and Android draws bullets without a gap.
        String notes = latest.notesHtml
                .replaceFirst("<h\\d>.*/issues/6\".*</h\\d>\n?", "")
                .replace("<li>", "<li>&nbsp;");
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(Html.fromHtml(notes, Html.FROM_HTML_MODE_COMPACT))
                .setNegativeButton("取消", null)
                .setPositiveButton("下载", (ignored, which) ->
                        open(activity, latest.apkUrl(), "无法打开下载链接"))
                .show();
        TextView message = dialog.findViewById(android.R.id.message);
        if (message != null) {
            message.setMovementMethod(LinkMovementMethod.getInstance());
        }
    }

    private void showIncompatibleDialog(Context context) {
        HostVersion host = module.hostVersion();
        String name = host.versionName() == null || host.versionName().isEmpty()
                ? "未知" : host.versionName();
        String version = host.versionCode() < 0
                ? name : name + "，版本代码 " + host.versionCode();
        new AlertDialog.Builder(context)
                .setTitle("不兼容")
                .setMessage("此版本BiliFix专为3.20.4版本打造，"
                        + "不兼容你当前使用的 B 站版本（" + version + "）。\n\n"
                        + "请查看新版说明，使用对应版本的 BiliFix。")
                .setNegativeButton("取消", null)
                .setPositiveButton("查看新版说明", (dialog, which) ->
                        open(context, PROJECT_MODERN_NOTICE_URL, "无法打开说明"))
                .show();
    }

    private void open(Context context, String url, String failure) {
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable throwable) {
            module.error("opening a page failed: " + url, throwable);
            Toast.makeText(context, failure, Toast.LENGTH_SHORT).show();
        }
    }
}

package com.xjw.bilifix.in.feature.settings;

import static com.xjw.bilifix.in.core.ModuleConstants.TARGET_PACKAGE;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import com.xjw.bilifix.in.core.HookApi;

import java.lang.reflect.Method;

/** Opens the BiliFix settings page for {@code bilibili://home/bf_settings}. */
final class SettingsDeepLinkHooks {
    private static final String SETTINGS_ACTIVITY =
            "com.bilibili.app.preferences.BiliPreferencesActivity";

    private final HookApi module;

    SettingsDeepLinkHooks(HookApi module) {
        this.module = module;
    }

    void install(ClassLoader classLoader) {
        module.installGroup("BiliFix settings deeplink", () -> installHooks(classLoader));
    }

    private void installHooks(ClassLoader classLoader) throws Throwable {
        Method dispatch = module.declaredMethod(
                module.load(classLoader, "tv.danmaku.bili.ui.intent.IntentHandlerActivity"),
                "y6", Intent.class, boolean.class);
        Method showFragment = module.declaredMethod(module.load(classLoader, SETTINGS_ACTIVITY),
                "Q6", CharSequence.class, String.class, Bundle.class, boolean.class);

        module.addHook("IntentHandlerActivity.y6 BiliFix settings", dispatch, chain -> {
            if (!matches((Intent) chain.getArg(0))) {
                return chain.proceed();
            }
            Activity activity = (Activity) chain.getThisObject();
            try {
                activity.startActivity(new Intent()
                        .setClassName(TARGET_PACKAGE, SETTINGS_ACTIVITY)
                        .putExtra("extra:key:fragment", SettingsUiHooks.PAGE_FRAGMENT)
                        .putExtra("extra:key:title", "BiliFix")
                        .putExtra(SettingsUiHooks.ARG_PAGE, true));
                activity.finish();
                module.info("settings deeplink opened: foreground=" + chain.getArg(1));
                return null;
            } catch (Throwable throwable) {
                module.error("settings deeplink launch failed", throwable);
                Toast.makeText(activity, "无法打开 BiliFix 设置", Toast.LENGTH_SHORT).show();
                return chain.proceed();
            }
        });

        // The activity passes only its own arguments on to the fragment, so add ours.
        module.addHook("BiliPreferencesActivity.Q6 BiliFix arguments", showFragment, chain -> {
            Intent intent = ((Activity) chain.getThisObject()).getIntent();
            if (intent == null || !intent.getBooleanExtra(SettingsUiHooks.ARG_PAGE, false)
                    || !SettingsUiHooks.PAGE_FRAGMENT.equals(chain.getArg(1))) {
                return chain.proceed();
            }
            Bundle original = (Bundle) chain.getArg(2);
            Bundle fragmentArguments = original == null ? new Bundle() : new Bundle(original);
            fragmentArguments.putBoolean(SettingsUiHooks.ARG_PAGE, true);
            Object[] arguments = chain.getArgs().toArray();
            arguments[2] = fragmentArguments;
            return chain.proceed(arguments);
        });
    }

    private static boolean matches(Intent intent) {
        Uri uri = intent.getData();
        if (uri == null) {
            // The host takes links from this extra as well.
            String extra = intent.getStringExtra("uri");
            uri = extra == null ? Uri.EMPTY : Uri.parse(extra);
        }
        return "bilibili".equalsIgnoreCase(uri.getScheme())
                && "home".equalsIgnoreCase(uri.getHost())
                && "/bf_settings".equals(uri.getPath());
    }
}

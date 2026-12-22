package com.xjw.bilifix.in.feature.share;

import static com.xjw.bilifix.in.core.ModuleConstants.TARGET_PACKAGE;

import android.content.Context;
import android.view.View;
import android.view.ViewParent;
import android.widget.ImageView;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.Setting;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Adds Android system sharing to host poster and image menus. */
public final class SystemShareHooks {
    private static final String SYSTEM_SHARE_ID = "bilifix_system_share";

    private final HookApi module;
    private final ClassLoader classLoader;
    private final ImageShareManager imageShareManager;
    private volatile WeakReference<View> lastDynamicImage = new WeakReference<>(null);

    private final Class<?> menuItemType;
    private final Method menuItemId;
    private final Constructor<?> newMenuItem;

    public SystemShareHooks(HookApi module, ClassLoader classLoader)
            throws ReflectiveOperationException {
        this.module = module;
        this.classLoader = classLoader;
        imageShareManager = new ImageShareManager(module, classLoader);
        menuItemType = load("com.bilibili.app.comm.supermenu.core.a");
        menuItemId = module.declaredMethod(menuItemType, "getItemId");
        newMenuItem = load("com.bilibili.app.comm.supermenu.core.d").getConstructor(
                Context.class, String.class, int.class, CharSequence.class);
    }

    public void install() {
        module.installGroup("poster system share", this::installPosterHook);
        module.installGroup("dynamic image system share", this::installDynamicImageHooks);
        module.installGroup("comment image system share", this::installCommentImageHooks);
    }

    private void installPosterHook() throws Throwable {
        String ui = "com.bilibili.app.comm.supermenu.share.pic.ui.";
        Class<?> itemClass = load(ui + "f");
        Class<?> listenerClass = load(ui + "PosterShareContainerView$b");
        Method fillMenu = module.declaredMethod(
                load(ui + "PosterShareContainerView"), "b", boolean.class, List.class);
        Constructor<?> newItem = itemClass.getConstructor(Context.class, String.class);
        Method bindItem = module.declaredMethod(
                itemClass, "b", String.class, String.class, String.class);
        Method setListener = module.declaredMethod(itemClass, "setListener", listenerClass);
        Method getType = module.declaredMethod(itemClass, "getType");
        Field itemIcon = module.declaredField(itemClass, "b");
        PosterView poster = new PosterView(module, load(ui + "PosterShareCoreView"));

        module.addHook("poster system-share item", fillMenu, chain -> {
            if (!module.isOn(Setting.SYSTEM_SHARE)) {
                return chain.proceed();
            }
            List<?> hostItems = (List<?>) chain.getArg(1);
            Object type = hostItems.isEmpty()
                    ? "vertical" : module.invoke(getType, hostItems.get(0));
            Context context = ((View) chain.getThisObject()).getContext();
            Object item = newItem.newInstance(context, type);
            module.invoke(bindItem, item, "系统分享", "", SYSTEM_SHARE_ID);
            ((ImageView) itemIcon.get(item)).setImageResource(shareIcon(context));
            module.invoke(setListener, item, HookApi.implement(listenerClass,
                    (proxy, method, args) -> {
                        sharePoster(poster, (View) args[0]);
                        return null;
                    }));
            List<Object> items = new ArrayList<>(hostItems);
            items.add(item);
            return chain.proceed(new Object[]{chain.getArg(0), items});
        });
    }

    private void sharePoster(PosterView poster, View item) {
        try {
            Object view = poster.around(item);
            String title = poster.title(view);
            imageShareManager.startImageShare(poster.source(view), poster.image(view),
                    title == null || title.isEmpty() ? "来自哔哩哔哩的图片分享" : title, "poster");
        } catch (Throwable throwable) {
            module.error("poster system-share click failed", throwable);
            imageShareManager.showToast("系统分享失败");
        }
    }

    private void installDynamicImageHooks() throws Throwable {
        String painting = "com.bilibili.bplus.followinglist.page.browser.painting.";
        for (String fragment : new String[]{"ImageViewerFragment", "AnimationImageViewerFragment",
                "LivePhotoImageViewerFragment"}) {
            Method onLongClick = module.declaredMethod(
                    load(painting + fragment), "onLongClick", View.class);
            module.addHook(fragment + ".onLongClick remember image", onLongClick, chain -> {
                if (module.isOn(Setting.SYSTEM_SHARE)) {
                    lastDynamicImage = new WeakReference<>((View) chain.getArg(0));
                }
                return chain.proceed();
            });
        }

        Class<?> presenterClass = load(painting + "r");
        Class<?> handlerClass = load(painting + "r$e");
        Method showMenu = module.declaredMethod(presenterClass, "r0",
                List.class, List.class, String.class, load("sf3.a"),
                boolean.class, boolean.class);
        Method getActivity = module.declaredMethod(presenterClass, "f0");
        Method onItemClick = module.declaredMethod(handlerClass, "b", menuItemType);
        Field imageUrl = module.declaredField(handlerClass, "d");

        module.addHook("dynamic image system-share click", onItemClick, chain -> {
            if (!isSystemItem(chain.getArg(0))) {
                return chain.proceed();
            }
            imageShareManager.startImageShare((String) imageUrl.get(chain.getThisObject()),
                    lastDynamicImage.get(), null, "dynamic-image");
            return true;
        });
        module.addHook("dynamic image system-share item", showMenu, chain -> {
            if (!module.isOn(Setting.SYSTEM_SHARE)) {
                return chain.proceed();
            }
            Context context = (Context) module.invoke(getActivity, chain.getThisObject());
            if (context == null) {
                return chain.proceed();
            }
            Object[] args = chain.getArgs().toArray();
            List<Object> items = new ArrayList<>((List<?>) args[1]);
            items.add(newSystemItem(context));
            args[1] = items;
            return chain.proceed(args);
        });
    }

    private void installCommentImageHooks() throws Throwable {
        Class<?> menuBuilder = load("gi.a");
        Method build = module.declaredMethod(menuBuilder, "build");
        Field menuContext = module.declaredField(menuBuilder, "a");
        Field menuItems = module.declaredField(menuBuilder, "d");
        Class<?> listener = load("com.bilibili.app.comment3.ui.widget.imageviewer.subview.a");
        Method onItemClick = module.declaredMethod(listener, "Kv", menuItemType);
        Field viewer = module.declaredField(listener, "a");

        module.addHook("comment image system-share click", onItemClick, chain -> {
            if (!isSystemItem(chain.getArg(0))) {
                return chain.proceed();
            }
            Object fragment = viewer.get(chain.getThisObject());
            imageShareManager.startImageShare(commentImageUrls(fragment),
                    (View) fragment.getClass().getField("H").get(fragment), null,
                    "comment-image");
            return true;
        });
        // CommentImageViewerImageFragment.qz builds this menu with a save_image item. Hooking
        // the builder avoids that fragment method, which API 102 cannot safely instrument.
        module.addHook("comment image system-share item", build, chain -> {
            if (module.isOn(Setting.SYSTEM_SHARE)) {
                @SuppressWarnings("unchecked")
                List<Object> items = (List<Object>) menuItems.get(chain.getThisObject());
                if (contains(items, "save_image") && !contains(items, SYSTEM_SHARE_ID)) {
                    items.add(newSystemItem(
                            (Context) menuContext.get(chain.getThisObject())));
                }
            }
            return chain.proceed();
        });
    }

    /** The viewer's image in the qualities the host knows, original first. */
    private List<String> commentImageUrls(Object fragment) throws Throwable {
        Object image = fragment.getClass().getField("N").get(fragment);
        if (image == null) {
            return Collections.emptyList();
        }
        Set<String> urls = new LinkedHashSet<>();
        for (String getter : new String[]{"a", "d", "e", "g"}) {
            String url = (String) module.invoke(
                    module.publicMethod(image.getClass(), getter), image);
            if (url != null && !url.isEmpty()) {
                urls.add(url);
            }
        }
        return new ArrayList<>(urls);
    }

    private Object newSystemItem(Context context) throws ReflectiveOperationException {
        return newMenuItem.newInstance(context, SYSTEM_SHARE_ID, shareIcon(context), "系统分享");
    }

    private boolean isSystemItem(Object item) throws Throwable {
        return module.isOn(Setting.SYSTEM_SHARE)
                && SYSTEM_SHARE_ID.equals(module.invoke(menuItemId, item));
    }

    private boolean contains(List<?> items, String id) throws Throwable {
        for (Object item : items) {
            if (id.equals(module.invoke(menuItemId, item))) {
                return true;
            }
        }
        return false;
    }

    private static int shareIcon(Context context) {
        int icon = context.getResources().getIdentifier(
                "biliplayer_ic_topbar_share_bold", "drawable", TARGET_PACKAGE);
        return icon == 0 ? android.R.drawable.ic_menu_share : icon;
    }

    private Class<?> load(String name) throws ClassNotFoundException {
        return module.load(classLoader, name);
    }

    /** Reads the host view that shows a poster above its share menu. */
    private static final class PosterView {
        private final HookApi module;
        private final Class<?> type;
        private final Field title;
        private final Field image;
        private final Field configuration;
        private final Method localPath;
        private final Method imageUrl;
        private final Field data;
        private final Field dataPicture;

        PosterView(HookApi module, Class<?> type) throws ReflectiveOperationException {
            this.module = module;
            this.type = type;
            title = module.declaredField(type, "d");
            image = module.declaredField(type, "p");
            configuration = module.declaredField(type, "G");
            localPath = module.declaredMethod(configuration.getType(), "e");
            imageUrl = module.declaredMethod(configuration.getType(), "f");
            data = module.declaredField(type, "x");
            dataPicture = module.declaredField(data.getType(), "mPicture");
        }

        Object around(View item) {
            ViewParent parent = item.getParent();
            while (!type.isInstance(parent)) {
                parent = parent.getParent();
            }
            return parent;
        }

        String title(Object view) throws IllegalAccessException {
            return (String) title.get(view);
        }

        View image(Object view) throws IllegalAccessException {
            return (View) image.get(view);
        }

        /** Prefers the file the host made, then the loaded poster, then the configured image. */
        String source(Object view) throws Throwable {
            Object settings = configuration.get(view);
            Object poster = data.get(view);
            String[] candidates = {
                    settings == null ? null : (String) module.invoke(localPath, settings),
                    poster == null ? null : (String) dataPicture.get(poster),
                    settings == null ? null : (String) module.invoke(imageUrl, settings)};
            for (String candidate : candidates) {
                if (candidate != null && !candidate.isEmpty()) {
                    return candidate;
                }
            }
            return null;
        }
    }
}

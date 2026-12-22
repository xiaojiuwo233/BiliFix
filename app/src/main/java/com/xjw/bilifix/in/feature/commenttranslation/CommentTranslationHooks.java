package com.xjw.bilifix.in.feature.commenttranslation;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import com.xjw.bilifix.in.R;
import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.HostApplication;
import com.xjw.bilifix.in.core.ProtoWire;
import com.xjw.bilifix.in.core.Setting;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedInterface;

/** Restores the domestic client's TranslateReply action in comment long-press menus. */
public final class CommentTranslationHooks {
    private static final String COMMENT = "com.bilibili.app.comment3.";
    private static final String REPLY = "com.bapis.bilibili.main.community.reply.v1.";
    private static final String TITLE_TRANSLATE = "翻译（BiliFix）";
    private static final String TITLE_TRANSLATING = "翻译中（BiliFix）";
    private static final String TITLE_SHOW_ORIGIN = "显示原文（BiliFix）";
    // Values of ReplyControl.translation_switch.
    private static final int SWITCH_ABSENT = 0;
    private static final int SWITCH_UNSUPPORTED = 1;
    private static final int TAG_DISPLAY_STATE = R.id.bilifix_comment_translation_state;

    private final HookApi module;
    private final ClassLoader classLoader;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    // The comment whose menu the host is building.
    private final ThreadLocal<MenuContext> pendingMenu = new ThreadLocal<>();
    // Main thread only. Host menu items are equal by value, so ours is matched by identity.
    private MenuContext shownMenu;
    // Main thread only. The host recycles these text views, so there are never many.
    private final Set<TextView> textViews = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<Long, Integer> serverSwitches = HookApi.boundedMap(2048);
    private final Map<Long, Translation> translations = HookApi.boundedMap(512);
    private MossTranslationClient client;
    // Bounded: tapping "translate" down a comment list must not pile up blocking calls.
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            2, 2, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(16), runnable -> {
                Thread thread = new Thread(runnable, "BiliFix-CommentTranslation");
                thread.setDaemon(true);
                return thread;
            });

    private final Class<?> commentClass;
    private final Class<?> environmentClass;
    private final Class<?> commentHostClass;
    private final Method commentId;
    private final Method commentOid;
    private final Method commentType;
    private final Method commentContent;
    private final Method contentText;
    private final Class<?> menuItemClass;
    private final Class<?> menuActionClass;
    private final Constructor<?> newMenuItem;
    private final Class<?> legacyTextView;
    private final Method setLegacyText;
    private final Method setNextText;
    // The rendered comment. Reading it after a bind spares a hook on the setters, which would
    // push the large bind methods into the interpreter.
    private final Field legacyText;
    private final Field nextText;

    public CommentTranslationHooks(HookApi module, ClassLoader classLoader)
            throws ReflectiveOperationException {
        this.module = module;
        this.classLoader = classLoader;
        executor.allowCoreThreadTimeOut(true);
        commentClass = load(COMMENT + "data.model.CommentItem");
        environmentClass = load(COMMENT + "ui.view.s");
        commentHostClass = load(COMMENT + "ui.i");
        commentId = module.declaredMethod(commentClass, "getId");
        commentOid = module.declaredMethod(commentClass, "t");
        commentType = module.declaredMethod(commentClass, "B");
        commentContent = module.declaredMethod(commentClass, "l");
        contentText = module.declaredMethod(commentContent.getReturnType(), "d");
        menuItemClass = load(COMMENT + "data.model.CommentItem$MenuItem");
        menuActionClass = load(COMMENT + "data.model.CommentItem$MenuItem$Action");
        newMenuItem = menuItemClass.getConstructor(menuActionClass, String.class, String.class);
        legacyTextView = load(COMMENT + "ui.widget.ExpandableTextView");
        setLegacyText = module.declaredMethod(
                legacyTextView, "n3", CharSequence.class, boolean.class);
        legacyText = module.declaredField(legacyTextView, "m");
        Class<?> nextTextView = load(COMMENT + "ui.nextwidget.NextExpandableTextView");
        setNextText = module.declaredMethod(
                nextTextView, "o3", CharSequence.class, boolean.class);
        nextText = module.declaredField(nextTextView, "m");
    }

    public void install() {
        String legacy = COMMENT + "ui.holder.handle.CommentContentRichTextHandler";
        String next = COMMENT + "ui.nextholder.handle.CommentNextContentRichTextHandler";
        module.installGroup("comment translation server switch", this::installServerSwitchHooks);
        module.installGroup("comment translation menu source",
                () -> installMenuSourceHooks(load(legacy), load(next)));
        module.installGroup("comment translation menu", this::installMenuHooks);
        module.installGroup("comment translation view binding", () -> {
            installBindingHook(load(legacy), load("xi.m"));
            installBindingHook(load(next), load("xi.c0"));
        });
    }

    private void installServerSwitchHooks() throws Throwable {
        Class<?> mapper = load(COMMENT + "data.source.v1.b");
        Class<?> reply = load(REPLY + "ReplyInfo");
        Class<?> subject = load(REPLY + "SubjectControl");
        Class<?> options = load(COMMENT + "utils.q");
        Method replyId = module.declaredMethod(reply, "getId");
        Method replyControl = module.declaredMethod(reply, "getReplyControl");
        Method toByteArray = module.publicMethod(load(REPLY + "ReplyControl"), "toByteArray");
        XposedInterface.Hooker hooker = chain -> {
            Object result = chain.proceed();
            if (module.isOn(Setting.AI_COMMENT_TRANSLATION)) {
                byte[] control = (byte[]) module.invoke(
                        toByteArray, module.invoke(replyControl, chain.getArg(0)));
                serverSwitches.put((Long) module.invoke(replyId, chain.getArg(0)),
                        (int) ProtoWire.varint(control, 37));
            }
            return result;
        };
        // The host's other overloads only fill in defaults and end up in these three.
        module.addHook("comment translation switch R", module.declaredMethod(
                mapper, "R", reply, String.class, options), hooker);
        module.addHook("comment translation switch U", module.declaredMethod(
                mapper, "U", reply, subject, boolean.class, String.class, options), hooker);
        module.addHook("comment translation switch Y", module.declaredMethod(
                mapper, "Y", reply, subject, options), hooker);
    }

    private void installMenuSourceHooks(Class<?>... textHandlers) throws Throwable {
        // Every comment menu passes here, without the row it belongs to.
        Method showMenu = module.declaredMethod(load(COMMENT + "ui.holder.CommentHolderHelper"),
                "f", Context.class, environmentClass, commentClass, commentHostClass,
                Integer.class, boolean.class, boolean.class, String.class);
        module.addHook("comment translation menu source", showMenu, chain -> {
            Object comment = chain.getArg(2);
            if (!module.isOn(Setting.AI_COMMENT_TRANSLATION) || comment == null) {
                return chain.proceed();
            }
            long rpid = longOf(commentId, comment);
            MenuContext pending = pendingMenu.get();
            return proceedWithMenu(chain, pending != null && pending.rpid == rpid
                    ? pending : menuContext(comment, shownView(rpid)));
        });
        // A long press on the text brings its view along, even one bound while the switch was off.
        for (Class<?> handler : textHandlers) {
            Method longPress = module.declaredMethod(handler, "t", handler, environmentClass,
                    commentClass, commentHostClass, int.class, View.class);
            module.addHook("comment translation long press", longPress, chain ->
                    module.isOn(Setting.AI_COMMENT_TRANSLATION)
                            ? proceedWithMenu(chain, menuContext(
                                    chain.getArg(2), (TextView) chain.getArg(5)))
                            : chain.proceed());
        }
    }

    private Object proceedWithMenu(XposedInterface.Chain chain, MenuContext context)
            throws Throwable {
        return context == null ? chain.proceed()
                : HookApi.withScope(pendingMenu, context, chain::proceed);
    }

    private void installMenuHooks() throws Throwable {
        Class<?> dialogClass = load(COMMENT + "ui.widget.menu.CommentMoreMenuDialog");
        Method setItems = module.declaredMethod(
                dialogClass, "Gx", List.class, load(COMMENT + "data.state.ThemeMode"));
        Method dismiss = module.publicMethod(dialogClass, "dismiss");
        Class<?> rowClass = load(COMMENT + "ui.widget.menu.c");
        Method bindRow = module.declaredMethod(rowClass, "J3", menuItemClass, load("sf3.l"));
        Field rowView = rowClass.getField("itemView");

        module.addHook("comment translation menu row click", bindRow, chain -> {
            Object result = chain.proceed();
            MenuContext context = shownMenu;
            if (context != null && chain.getArg(0) == context.item) {
                // Replaces the host's listener, which would copy the comment.
                ((View) rowView.get(chain.getThisObject())).setOnClickListener(row -> {
                    // The menu stays on screen while it closes; take one tap.
                    row.setOnClickListener(null);
                    try {
                        onMenuClick(context);
                        Object dialog = context.dialog.get();
                        if (dialog != null) {
                            module.invoke(dismiss, dialog);
                        }
                    } catch (Throwable throwable) {
                        module.error("comment translation click failed: rpid=" + context.rpid,
                                throwable);
                    }
                });
            }
            return result;
        });
        module.addHook("comment translation menu item", setItems, chain -> {
            MenuContext context = pendingMenu.get();
            if (context == null) {
                return chain.proceed();
            }
            DisplayState display = displayState(context.view.get(), context.rpid);
            Translation translation = translations.get(context.rpid);
            String title = display != null && display.showingTranslation ? TITLE_SHOW_ORIGIN
                    : translation != null && translation.loading.get()
                    ? TITLE_TRANSLATING : TITLE_TRANSLATE;
            @SuppressWarnings({"rawtypes", "unchecked"})
            Object copy = Enum.valueOf((Class<? extends Enum>) menuActionClass, "COPY");
            context.item = newMenuItem.newInstance(copy, title, null);
            context.dialog = new WeakReference<>(chain.getThisObject());
            shownMenu = context;
            List<Object> items = new ArrayList<>((List<?>) chain.getArg(0));
            items.add(context.item);
            return chain.proceed(new Object[]{items, chain.getArg(1)});
        });
    }

    private void installBindingHook(Class<?> handler, Class<?> binding) throws Throwable {
        Field textView = module.declaredField(binding, "b");
        Method bind = module.declaredMethod(handler, "r", commentClass, binding,
                environmentClass, commentHostClass, int.class);
        module.addHook("comment translation binding", bind, chain -> {
            if (!module.isOn(Setting.AI_COMMENT_TRANSLATION)) {
                return chain.proceed();
            }
            TextView view = (TextView) textView.get(chain.getArg(1));
            Object comment = chain.getArg(0);
            long rpid = longOf(commentId, comment);
            DisplayState previous = displayState(view, rpid);
            Object result = chain.proceed();
            DisplayState display = remember(view, rpid, comment);
            // The host binds a row again in place, for example after a like.
            Translation translation = previous != null && previous.showingTranslation
                    ? translations.get(rpid) : null;
            if (translation != null) {
                display.showingTranslation = true;
                setText(view, translation.text);
            }
            return result;
        });
    }

    /** Returns null for a comment that cannot be translated. */
    private MenuContext menuContext(Object comment, TextView view) throws Throwable {
        long rpid = longOf(commentId, comment);
        int serverSwitch = serverSwitches.getOrDefault(rpid, SWITCH_ABSENT);
        if (serverSwitch == SWITCH_UNSUPPORTED || serverSwitch == SWITCH_ABSENT
                && !looksLikeForeignLanguage(rawText(comment))) {
            return null;
        }
        if (view != null && displayState(view, rpid) == null) {
            remember(view, rpid, comment);
        }
        return new MenuContext(
                rpid, longOf(commentOid, comment), longOf(commentType, comment), view);
    }

    private void onMenuClick(MenuContext context) {
        TextView view = context.view.get();
        DisplayState display = displayState(view, context.rpid);
        Translation translation = translations.computeIfAbsent(
                context.rpid, ignored -> new Translation());
        if (display != null && display.showingTranslation) {
            display.showingTranslation = false;
            setText(view, display.original);
        } else if (translation.text != null) {
            showTranslation(context, translation.text);
        } else if (translation.loading.compareAndSet(false, true)) {
            try {
                executor.execute(() -> translate(context, translation));
            } catch (RejectedExecutionException rejected) {
                translation.loading.set(false);
                toast("翻译请求过多，请稍后重试");
            }
        }
    }

    private void translate(MenuContext context, Translation translation) {
        try {
            String text = client().translate(context.type, context.oid, context.rpid);
            if (text.isEmpty()) {
                throw new IllegalStateException("the server sent no translation");
            }
            translation.text = text;
            mainHandler.post(() -> showTranslation(context, text));
        } catch (Throwable throwable) {
            module.error("comment translation failed: type=" + context.type
                    + " oid=" + context.oid + " rpid=" + context.rpid, throwable);
            mainHandler.post(() -> toast("评论翻译失败，请稍后重试"));
        } finally {
            translation.loading.set(false);
        }
    }

    /** Built on the first request: it initializes host gRPC classes. */
    private synchronized MossTranslationClient client() throws Throwable {
        if (client == null) {
            client = new MossTranslationClient(module, classLoader);
        }
        return client;
    }

    private void showTranslation(MenuContext context, String text) {
        TextView view = context.view.get();
        DisplayState display = displayState(view, context.rpid);
        if (display != null) {
            display.showingTranslation = true;
            setText(view, text);
        }
    }

    private void setText(TextView view, CharSequence text) {
        try {
            module.invoke(legacyTextView.isInstance(view) ? setLegacyText : setNextText,
                    view, text, false);
            view.requestLayout();
        } catch (Throwable throwable) {
            module.error("comment text update failed", throwable);
        }
    }

    private DisplayState remember(TextView view, long rpid, Object comment) throws Throwable {
        // Opus comments hide the text view, which then still holds a recycled row's text.
        Field text = legacyTextView.isInstance(view) ? legacyText : nextText;
        CharSequence rendered = view.getVisibility() == View.VISIBLE
                ? (CharSequence) text.get(view) : null;
        DisplayState display = new DisplayState(
                rpid, hasText(rendered) ? rendered : rawText(comment));
        view.setTag(TAG_DISPLAY_STATE, display);
        textViews.add(view);
        return display;
    }

    /** What a view shows of a comment, or null when it shows another one. */
    private static DisplayState displayState(TextView view, long rpid) {
        DisplayState display = view == null
                ? null : (DisplayState) view.getTag(TAG_DISPLAY_STATE);
        return display != null && display.rpid == rpid ? display : null;
    }

    /**
     * A comment can have several text views: in a list, in its reply detail, and in the list
     * under a translucent image viewer. The menu belongs to the one in the focused window.
     */
    private TextView shownView(long rpid) {
        TextView shown = null;
        for (TextView view : textViews) {
            if (displayState(view, rpid) != null && view.isShown()) {
                if (view.hasWindowFocus()) {
                    return view;
                }
                shown = view;
            }
        }
        return shown;
    }

    private long longOf(Method getter, Object comment) throws Throwable {
        return (Long) module.invoke(getter, comment);
    }

    private String rawText(Object comment) throws Throwable {
        Object content = module.invoke(commentContent, comment);
        String text = content == null ? null : (String) module.invoke(contentText, content);
        return text == null ? "" : text;
    }

    private static void toast(String message) {
        Toast.makeText(HostApplication.get(), message, Toast.LENGTH_SHORT).show();
    }

    private Class<?> load(String name) throws ClassNotFoundException {
        return module.load(classLoader, name);
    }

    private static boolean hasText(CharSequence value) {
        return value != null && TextUtils.getTrimmedLength(value) > 0;
    }

    private static boolean looksLikeForeignLanguage(String text) {
        if (text == null || text.trim().length() < 2) {
            return false;
        }
        int foreignLetters = 0;
        int han = 0;
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            index += Character.charCount(codePoint);
            if (!Character.isLetter(codePoint)) {
                continue;
            }
            Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
            if (script == Character.UnicodeScript.HAN) {
                han++;
            } else if (script == Character.UnicodeScript.LATIN
                    || script == Character.UnicodeScript.ARABIC
                    || script == Character.UnicodeScript.CYRILLIC
                    || script == Character.UnicodeScript.DEVANAGARI
                    || script == Character.UnicodeScript.HANGUL
                    || script == Character.UnicodeScript.HEBREW
                    || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA
                    || script == Character.UnicodeScript.THAI) {
                foreignLetters++;
            }
        }
        return foreignLetters >= 3 && foreignLetters >= han;
    }

    private static final class Translation {
        final AtomicBoolean loading = new AtomicBoolean();
        volatile String text;
    }

    /** Tag of a comment's text view. Main thread only. */
    private static final class DisplayState {
        final long rpid;
        final CharSequence original;
        boolean showingTranslation;

        DisplayState(long rpid, CharSequence original) {
            this.rpid = rpid;
            this.original = original;
        }
    }

    private static final class MenuContext {
        final long rpid;
        final long oid;
        final long type;
        final WeakReference<TextView> view;
        Object item;
        WeakReference<Object> dialog;

        MenuContext(long rpid, long oid, long type, TextView view) {
            this.rpid = rpid;
            this.oid = oid;
            this.type = type;
            this.view = new WeakReference<>(view);
        }
    }
}

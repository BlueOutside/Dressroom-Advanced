package dev.denver.dressroomadvanced;

import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Native Buds/output pages keep their lifecycle, with a fullscreen artwork presentation. */
final class MediaAuxiliaryPage {
    static final String ANCHOR = "dressroom.media.auxiliary.unanchored";
    private static final String MUSIC_PAGE = "com.samsung.android.app.facewidget.pages.music.FaceWidgetMusicPage";
    private static final Map<ViewGroup, Session> sessions = new WeakHashMap<>();
    private static final Set<Class<?>> installed = Collections.newSetFromMap(new WeakHashMap<>());

    private MediaAuxiliaryPage() {}

    static void install(DressroomModule module, ClassLoader loader) {
        try {
            Class<?> controller = Class.forName(
                    "com.samsung.android.app.facewidget.FaceWidgetNotificationController", false, loader);
            if (installed.contains(controller)) return;
            var show = NativeContract.method(controller, "createFullScreenView", void.class, View.class);
            try (HookTransaction hooks = new HookTransaction()) {
                hooks.add(module.hook(show).setId("dressroom-advanced.media-auxiliary-page")
                        .intercept(chain -> {
                            View page = (View) chain.getArg(0);
                            Session session = null;
                            if (isAuxiliary(page)) {
                                View anchor = MediaFullscreenExtras.auxiliaryAnchor(page);
                                if (anchor == null) anchor = OneUi85FullscreenArt.auxiliaryAnchor(page);
                                if (anchor != null) {
                                    try { session = begin(page, anchor, feature(page)); }
                                    catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                                        module.report("Media auxiliary artwork presentation unavailable", error);
                                        session = begin(page, anchor, null);
                                    }
                                }
                            }
                            boolean completed = false;
                            try {
                                Object result = chain.proceed();
                                completed = true;
                                return result;
                            } finally {
                                if (session != null) {
                                    if (completed) session.confirm();
                                    else session.close();
                                }
                            }
                        })::unhook);
                module.deoptimize(show);
                hooks.commit();
                installed.add(controller);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            module.report("Optional native media auxiliary pages unavailable", error);
        }
    }

    private static boolean isAuxiliary(View view) {
        if (view == null) return false;
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
            String name = type.getName();
            if (name.equals("com.android.systemui.media.mediaoutput.MediaOutputView")
                    || name.equals("com.android.systemui.media.soundcraft.SoundCraftView")) return true;
        }
        return false;
    }

    private static Object feature(View page) throws ReflectiveOperationException {
        for (Class<?> type = page.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField("feature");
                if (!field.getType().getName().equals("com.android.systemui.media.mediaoutput.compose.common.Feature"))
                    throw new NoSuchFieldException("Unexpected native media feature type");
                field.setAccessible(true);
                return field.get(page);
            } catch (NoSuchFieldException missing) {
                if (type.getSuperclass() == null) throw missing;
            }
        }
        return null;
    }

    static Session begin(View page, View anchor, Object feature) throws ReflectiveOperationException {
        if (!anchor.isAttachedToWindow() || !(anchor.getRootView() instanceof ViewGroup root)
                || isActive(root)) return null;
        Session session = new Session(page, anchor, root, feature);
        sessions.put(root, session);
        page.addOnAttachStateChangeListener(session);
        root.invalidate();
        return session;
    }

    static boolean isActive(View root) {
        Session session = sessions.get(root);
        if (session == null) return false;
        View page = session.page.get(), anchor = session.anchor.get();
        if (page == null || anchor == null || !anchor.isAttachedToWindow()
                || anchor.getRootView() != root || !session.pending &&
                        (!page.isAttachedToWindow() || page.getRootView() != root)) {
            session.close();
            return false;
        }
        return true;
    }

    static boolean isMusicPage(View view) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass())
            if (MUSIC_PAGE.equals(type.getName())) return true;
        return false;
    }

    static boolean sameDisplay(View anchor, View request) {
        try {
            var requested = request.getContext().getDisplay();
            return requested == null || anchor.getDisplay() != null
                    && requested.getDisplayId() == anchor.getDisplay().getDisplayId();
        } catch (UnsupportedOperationException unavailable) { return true; }
    }

    static final class Session implements View.OnAttachStateChangeListener {
        final WeakReference<View> page, anchor;
        final WeakReference<ViewGroup> root;
        final Object previousAnchor, previousRect;
        final WeakReference<Object> feature;
        final Field anchorField, rectField;
        boolean pending = true, closed;

        Session(View page, View anchor, ViewGroup root, Object feature) throws ReflectiveOperationException {
            this.page = new WeakReference<>(page); this.anchor = new WeakReference<>(anchor);
            this.root = new WeakReference<>(root); this.feature = new WeakReference<>(feature);
            if (feature != null) {
                anchorField = NativeContract.field(feature.getClass(), "anchorViewTag", String.class);
                rectField = NativeContract.field(feature.getClass(), "fromRect", Rect.class);
                previousAnchor = anchorField.get(feature); previousRect = rectField.get(feature);
                // A cover anchor also sets the output card's width and vertical position.
                // Neither Samsung's small cover nor our fullscreen layer is a suitable
                // route-sheet anchor. A deliberately unresolved tag keeps native anchor
                // callbacks from restoring that frame, selecting the centered layout.
                anchorField.set(feature, ANCHOR); rectField.set(feature, null);
            } else {
                anchorField = rectField = null;
                previousAnchor = previousRect = null;
            }
        }

        void confirm() {
            pending = false;
            ViewGroup owner = root.get();
            if (owner == null || !isActive(owner)) close();
        }

        @Override public void onViewAttachedToWindow(View view) {}
        @Override public void onViewDetachedFromWindow(View view) { close(); }

        void close() {
            if (closed) return;
            closed = true;
            View content = page.get();
            ViewGroup owner = root.get();
            if (content != null) content.removeOnAttachStateChangeListener(this);
            if (owner != null && sessions.get(owner) == this) sessions.remove(owner);
            Object model = feature.get();
            if (model != null) try {
                if (ANCHOR.equals(anchorField.get(model))) {
                    anchorField.set(model, previousAnchor);
                    rectField.set(model, previousRect);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                DressroomModule.note("Native media auxiliary cleanup", error);
            }
            if (owner != null) owner.invalidate();
        }
    }
}

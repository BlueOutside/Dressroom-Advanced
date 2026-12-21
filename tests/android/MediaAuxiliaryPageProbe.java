package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/** Native auxiliary ownership/anchor cleanup without connecting to Buds or routing audio. */
public final class MediaAuxiliaryPageProbe {
    public static final class Feature {
        public String anchorViewTag = "tag_nowbar_media_album_art";
        public Rect fromRect = new Rect(10, 20, 110, 120);
        public final Object dismissCallback = new Object();
        public int from = 10;
    }
    public static final class InvalidFeature {
        public String anchorViewTag = "original";
        public String fromRect = "wrong ABI";
    }
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    static void run(Context context, AndroidProbeActivity.Scene scene) throws Exception {
        checks = 0;
        FrameLayout ancestor = new FrameLayout(context), anchor = new FrameLayout(context);
        var music = new com.samsung.android.app.facewidget.pages.music.FaceWidgetMusicPage(context);
        View source = new View(context), detail = new View(context);
        music.addView(source, new FrameLayout.LayoutParams(100, 100));
        ancestor.addView(music, new FrameLayout.LayoutParams(200, 200));
        ancestor.setAlpha(.6f); music.setAlpha(0f); anchor.setTag("owned artwork tag");
        scene.attach(ancestor, 250, 300); scene.attach(anchor, 300, 600);
        ViewGroup root = (ViewGroup) anchor.getRootView();
        Class<?> backdrop = Class.forName(MediaFullscreenExtras.class.getName() + "$Backdrop");
        var constructor = backdrop.getDeclaredConstructor(ViewGroup.class); constructor.setAccessible(true);
        Object layer = constructor.newInstance(root); // Remains detached; no playback starts.
        var alpha = backdrop.getDeclaredMethod("artworkAlpha", View.class, ViewGroup.class); alpha.setAccessible(true);
        Feature feature = new Feature();
        Rect originalRect = feature.fromRect;
        Object dismiss = feature.dismissCallback;
        try {
            check((Float) alpha.invoke(layer, source, root) == 0f, "Normal hidden music page was ignored");
            check(OneUi85FullscreenArt.opacity(source, root) == 0f, "Legacy normal hidden page was ignored");
            var session = MediaAuxiliaryPage.begin(detail, anchor, feature);
            check(session != null && MediaAuxiliaryPage.isActive(root), "Native page creation lost pending artwork ownership");
            check(MediaAuxiliaryPage.ANCHOR.equals(feature.anchorViewTag) && feature.fromRect == null,
                    "Output retained a cover-sized card instead of native centered sizing");
            check(root.findViewWithTag(feature.anchorViewTag) == null && "owned artwork tag".equals(anchor.getTag()),
                    "Native anchor callback can replace the centered layout with artwork bounds");
            check(feature.from == 10 && feature.dismissCallback == dismiss, "Lockscreen or native dismissal policy changed");
            scene.attach(detail, 300, 600); session.confirm();
            check(MediaAuxiliaryPage.isActive(root), "Attached native detail page did not retain artwork");
            check(Math.abs((Float) alpha.invoke(layer, source, root) - .6f) < .001f,
                    "Modern artwork inherited the detail page's music fade");
            check(Math.abs(OneUi85FullscreenArt.opacity(source, root) - .6f) < .001f,
                    "Legacy artwork inherited the detail page's music fade");
            ancestor.setAlpha(.3f); music.setAlpha(.5f);
            check(Math.abs((Float) alpha.invoke(layer, source, root) - .3f) < .001f,
                    "Auxiliary presentation overrode unrelated parent fade");
            check(MediaAuxiliaryPage.begin(new View(context), anchor, new Feature()) == null,
                    "A second request replaced another native detail page's ownership");
            scene.root.removeView(detail);
            check(!MediaAuxiliaryPage.isActive(root), "Dismissed detail page retained artwork ownership");
            check("owned artwork tag".equals(anchor.getTag()) && "tag_nowbar_media_album_art".equals(feature.anchorViewTag)
                            && feature.fromRect == originalRect, "Native dismissal failed to restore anchor state");
            check(Math.abs((Float) alpha.invoke(layer, source, root) - .15f) < .001f,
                    "Normal artwork fade did not resume after dismissal");
            session = MediaAuxiliaryPage.begin(detail, anchor, feature);
            session.confirm(); // Native code declined to attach this request.
            check(!MediaAuxiliaryPage.isActive(root) && feature.fromRect == originalRect,
                    "Unattached request left a pending presentation override");
            session = MediaAuxiliaryPage.begin(detail, anchor, feature);
            scene.attach(detail, 300, 600); session.confirm();
            feature.anchorViewTag = "new native owner"; Rect replacement = new Rect(1, 2, 33, 44);
            feature.fromRect = replacement;
            scene.root.removeView(detail);
            check("new native owner".equals(feature.anchorViewTag) && feature.fromRect == replacement,
                    "Cleanup overwrote a newer native feature writer");
            InvalidFeature invalid = new InvalidFeature();
            try {
                MediaAuxiliaryPage.begin(detail, anchor, invalid);
                throw new AssertionError("Invalid native feature ABI accepted");
            } catch (NoSuchFieldException expected) {
                check("original".equals(invalid.anchorViewTag) && !MediaAuxiliaryPage.isActive(root),
                        "Failed feature validation partially changed the native presentation");
            }
            System.out.println("Native Buds/output artwork, anchors and lifecycle: " + checks + " checks passed");
        } finally {
            scene.root.removeView(detail); scene.root.removeView(anchor); scene.root.removeView(ancestor);
        }
    }
}

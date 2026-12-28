package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;

/** Custom placement must not restore an offset from before a native animation. */
public final class WidgetMovementOwnershipProbe {
    private static int checks;

    private static class CurrentPage {
        View current;
        public View getCurrentClockView() { return current; }
    }
    private static class StaticPage {
        public static View getCurrentClockView() { return null; }
    }
    private static class WrongResultPage {
        public Object getCurrentClockView() { return null; }
    }
    private static class WrongArgumentsPage {
        public View getCurrentClockView(int ignored) { return null; }
    }

    private static void rejectsPage(Class<?> page) throws Exception {
        try {
            WidgetLayoutCompletion.currentClock(page);
            throw new AssertionError("Accepted incompatible current-clock page: " + page);
        } catch (NoSuchMethodException expected) { checks++; }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static void blendOwnership(Context context, FrameLayout screen, View widget) {
        View first = new View(context), replacement = new View(context);
        screen.addView(first);
        check(first.isAttachedToWindow(), "Blend lifecycle fixture is not attached");
        DepthAodBlend.update(first, .5f);
        check(Float.valueOf(.5f).equals(DepthAodBlend.amount(widget)), "Shared widget missed native blend");
        DepthAodBlend.update(first, .8f);
        check(Float.valueOf(.8f).equals(DepthAodBlend.amount(widget)), "Latest native blend was lost");
        screen.removeView(first);
        check(DepthAodBlend.amount(widget) == null, "Detached clock retained the window's AOD blend");
        screen.addView(first);
        check(DepthAodBlend.amount(widget) == null, "Reattachment resurrected a stale ambient session");
        screen.addView(replacement);
        DepthAodBlend.update(first, 1f);
        DepthAodBlend.update(replacement, 1f);
        screen.removeView(first);
        check(Float.valueOf(1f).equals(DepthAodBlend.amount(widget)),
                "Equal progress failed to transfer ownership to the replacement");
        screen.addView(first);
        DepthAodBlend.update(first, 1f);
        DepthAodBlend.update(replacement, 0f);
        screen.removeView(first);
        check(Float.valueOf(0f).equals(DepthAodBlend.amount(widget)),
                "Outgoing clock detach cleared its replacement's awake blend");
        screen.removeView(replacement);
        check(DepthAodBlend.amount(widget) == null, "Replacement cleanup lost native dozing fallback");

        FrameLayout rootA = new FrameLayout(context), rootB = new FrameLayout(context);
        View a = new View(context), b = new View(context);
        rootA.addView(a); rootB.addView(b);
        DepthAodBlend.update(a, 1f); DepthAodBlend.update(b, 0f);
        check(Float.valueOf(1f).equals(DepthAodBlend.amount(rootA))
                        && Float.valueOf(0f).equals(DepthAodBlend.amount(rootB)),
                "Independent window roots shared a doze observation");
        // Detached trees exercise reparenting without an attachment callback.
        rootA.removeView(a); rootB.addView(a);
        check(DepthAodBlend.amount(rootA) == null, "Reparented clock retained its old root's blend");
        check(Float.valueOf(0f).equals(DepthAodBlend.amount(rootB)),
                "Reparenting silently replaced another root's current emitter");
    }

    static void run(Context context, AndroidProbeActivity.Scene scene) throws Exception {
        checks=0;
        // The loaded page contract decides docking ownership independently of host firmware.
        CurrentPage page = new CurrentPage();
        var currentClock = WidgetLayoutCompletion.currentClock(CurrentPage.class);
        View outgoing = new View(context), incoming = new View(context);
        page.current = outgoing;
        check(currentClock.invoke(page) == outgoing, "Page current-clock contract lost its owner");
        page.current = incoming;
        check(currentClock.invoke(page) == incoming, "Page current-clock getter retained an outgoing clock");
        rejectsPage(StaticPage.class);
        rejectsPage(WrongResultPage.class);
        rejectsPage(WrongArgumentsPage.class);
        ClassLoader missingPage = new ClassLoader(WidgetMovementOwnershipProbe.class.getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve)
                    throws ClassNotFoundException {
                if (name.equals(WidgetLayoutCompletion.CLOCK_PAGE)) throw new ClassNotFoundException(name);
                return super.loadClass(name, resolve);
            }
        };
        check(!WidgetLayoutCompletion.hasCurrentClockPage(missingPage),
                "Missing provider page disabled the legacy docking fallback");
        FrameLayout screen = new FrameLayout(context), widgets = new FrameLayout(context);
        screen.addView(widgets);
        scene.attach(screen,1000,1600);
        screen.layout(0, 0, 1000, 1600);
        widgets.layout(50, 100, 250, 200);
        blendOwnership(context, screen, widgets);
        class Watched extends FrameLayout {
            int visits;
            Watched(Context owner) { super(owner); }
            @Override public boolean isShown() { visits++; return false; }
        }
        Watched watched = new Watched(context);
        WidgetDepthBlur.watch(watched, true);
        screen.addView(watched);
        WidgetDepthBlur.watch(watched, true);
        watched.visits = 0;
        screen.getViewTreeObserver().dispatchOnPreDraw();
        check(watched.visits == 1, "Detached observer merged duplicate widget listeners");
        screen.removeView(watched);
        watched.visits = 0;
        screen.getViewTreeObserver().dispatchOnPreDraw();
        check(watched.visits == 0, "Detached widget kept receiving window draws");
        screen.addView(watched);
        watched.visits = 0;
        screen.getViewTreeObserver().dispatchOnPreDraw();
        check(watched.visits == 1, "Widget lost its listener on reattachment");
        WidgetDepthBlur.watch(watched, false);
        screen.removeView(watched);
        Bundle settings = new Bundle();
        settings.putInt("anchor", 5);
        settings.putFloat("freeX", .8f);
        settings.putFloat("freeY", .6f);
        widgets.setTranslationX(12);
        widgets.setTranslationY(23);
        WidgetPlacement.apply(widgets, settings, null);
        widgets.getViewTreeObserver().dispatchOnPreDraw();
        check(widgets.getTranslationX() != 12, "Custom placement did not run");
        WidgetPlacement.clear(widgets);
        check(widgets.getTranslationX() == 12 && widgets.getTranslationY() == 23,
                "Ordinary clear changed the native baseline");

        WidgetPlacement.apply(widgets, settings, null);
        widgets.getViewTreeObserver().dispatchOnPreDraw();
        widgets.setTranslationX(40);
        widgets.setTranslationY(55);
        widgets.getViewTreeObserver().dispatchOnPreDraw();
        WidgetPlacement.clear(widgets);
        check(widgets.getTranslationX() == 40 && widgets.getTranslationY() == 55,
                "Clear restored stale offsets after native movement");

        WidgetPlacement.apply(widgets, settings, null);
        widgets.getViewTreeObserver().dispatchOnPreDraw();
        widgets.setTranslationX(90);
        WidgetPlacement.clear(widgets);
        check(widgets.getTranslationX() == 90 && widgets.getTranslationY() == 55,
                "Clear overwrote native movement before the next draw");

        WidgetPlacement.apply(widgets, settings, null);
        widgets.getViewTreeObserver().dispatchOnPreDraw();
        widgets.setTranslationY(71);
        widgets.getViewTreeObserver().dispatchOnPreDraw();
        WidgetPlacement.clear(widgets);
        check(widgets.getTranslationX() == 90 && widgets.getTranslationY() == 71,
                "One native axis write changed the other axis baseline");
        System.out.println("Widget/native translation ownership: " + checks + " checks passed");
    }
}

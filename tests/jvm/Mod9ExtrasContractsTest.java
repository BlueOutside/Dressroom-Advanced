package dev.denver.dressroomadvanced;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

public final class Mod9ExtrasContractsTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    @FunctionalInterface
    private interface Checked {
        void run() throws Exception;
    }

    private static void fails(Checked action, Class<? extends Throwable> type, String message)
            throws Exception {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (Throwable thrown) {
            if (!type.isInstance(thrown)) throw thrown;
            checks++;
        }
    }

    private static URLClassLoader compileFixture(Path root, Map<String, String> sources)
            throws IOException {
        Path srcDir = root.resolve("src");
        Path clsDir = root.resolve("cls");
        Files.createDirectories(clsDir);
        List<String> files = new ArrayList<>();
        for (var entry : sources.entrySet()) {
            Path target = srcDir.resolve(entry.getKey());
            Files.createDirectories(target.getParent());
            Files.writeString(target, entry.getValue(), StandardCharsets.UTF_8);
            files.add(target.toString());
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        check(compiler != null, "System JavaCompiler required for Mod9 contracts");
        List<String> args = new ArrayList<>();
        args.add("--release");
        args.add("17");
        args.add("-encoding");
        args.add("UTF-8");
        args.add("-classpath");
        args.add(System.getProperty("java.class.path"));
        args.add("-d");
        args.add(clsDir.toString());
        args.addAll(files);
        int rc = compiler.run(null, null, null, args.toArray(String[]::new));
        check(rc == 0, "Fixture javac failed with code " + rc);
        return new URLClassLoader(
                new URL[] {clsDir.toUri().toURL()},
                Mod9ExtrasContractsTest.class.getClassLoader());
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var stream = Files.walk(root)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static DexSignatures.Body body(
            String owner,
            String name,
            List<String> params,
            String result,
            String anchor,
            List<DexSignatures.Call> calls) {
        return new DexSignatures.Body(
                owner,
                name,
                params,
                result,
                0x1,
                Map.of(anchor, 0),
                List.of(),
                List.of(),
                calls);
    }

    private static void verifyNowBarExtrasEndCallbacks(Path tempRoot) throws Exception {
        Map<String, String> src = new LinkedHashMap<>();
        src.put(
                "com/android/systemui/power/feature/charginganimation/ChargingAnimationUI$forceDismissRunnable$1.java",
                "package com.android.systemui.power.feature.charginganimation;\n"
                        + "public class ChargingAnimationUI$forceDismissRunnable$1 implements Runnable {\n"
                        + "    @Override public void run() {}\n"
                        + "}\n");
        src.put(
                "com/android/systemui/power/feature/charginganimation/ChargingAnimationUI.java",
                "package com.android.systemui.power.feature.charginganimation;\n"
                        + "public class ChargingAnimationUI {\n"
                        + "    private ChargingAnimationUI$forceDismissRunnable$1 forceDismissRunnable;\n"
                        + "    public void dismissOverlay() {}\n"
                        + "}\n");
        src.put(
                "com/android/systemui/power/view/ChargerNowBarView.java",
                "package com.android.systemui.power.view;\n"
                        + "public class ChargerNowBarView {}\n");
        src.put(
                "com/android/systemui/power/view/ChargerNowBarView$addOnChargerAnimationEndHandler$2.java",
                "package com.android.systemui.power.view;\n"
                        + "public class ChargerNowBarView$addOnChargerAnimationEndHandler$2 {\n"
                        + "    public Object invokeSuspend(Object obj) { return null; }\n"
                        + "}\n");
        src.put(
                "com/android/systemui/power/view/ChargerNowBarView$other$1.java",
                "package com.android.systemui.power.view;\n"
                        + "public class ChargerNowBarView$other$1 {\n"
                        + "    public Object invokeSuspend(Object obj) { return null; }\n"
                        + "}\n");

        try (URLClassLoader loader = compileFixture(tempRoot.resolve("nb_concrete"), src)) {
            Class<?> ui =
                    loader.loadClass(
                            "com.android.systemui.power.feature.charginganimation.ChargingAnimationUI");
            Class<?> card = loader.loadClass("com.android.systemui.power.view.ChargerNowBarView");
            String uiDesc = DexSignatures.descriptor(ui);
            DexSignatures.Call dismissCall =
                    new DexSignatures.Call(10, uiDesc, "dismissOverlay", List.of(), "V", false);
            DexSignatures.Body wrongInner =
                    body(
                            "Lcom/android/systemui/power/view/ChargerNowBarView$other$1;",
                            "invokeSuspend",
                            List.of("Ljava/lang/Object;"),
                            "Ljava/lang/Object;",
                            "addOnChargerAnimationEndHandler, call onChargerAnimationEnd()",
                            List.of());
            DexSignatures.Body endLambda =
                    body(
                            "Lcom/android/systemui/power/view/ChargerNowBarView$addOnChargerAnimationEndHandler$2;",
                            "invokeSuspend",
                            List.of("Ljava/lang/Object;"),
                            "Ljava/lang/Object;",
                            "addOnChargerAnimationEndHandler, call onChargerAnimationEnd()",
                            List.of(dismissCall));
            List<Method> callbacks =
                    NowBarExtras.resolveEndCallbacks(
                            loader, ui, card, anchors -> List.of(wrongInner, endLambda));
            check(callbacks.size() == 2, "Expected both charging dismissal callbacks");
            check(
                    callbacks
                            .get(0)
                            .getDeclaringClass()
                            .getName()
                            .endsWith("ChargingAnimationUI$forceDismissRunnable$1"),
                    "Concrete forceDismissRunnable field type must resolve directly");
            check(
                    callbacks
                            .get(1)
                            .getDeclaringClass()
                            .getName()
                            .endsWith("ChargerNowBarView$addOnChargerAnimationEndHandler$2"),
                    "Shifted $2 addOnChargerAnimationEndHandler coroutine must resolve structurally");

            fails(
                    () -> NowBarExtras.resolveEndCallbacks(loader, ui, card, anchors -> List.of(wrongInner)),
                    NoSuchMethodException.class,
                    "Missing dismissOverlay call must fail structural resolution");
            fails(
                    () ->
                            NowBarExtras.resolveEndCallbacks(
                                    loader, ui, card, anchors -> List.of(endLambda, endLambda)),
                    NoSuchMethodException.class,
                    "Ambiguous end callbacks must fail resolution");
        }

        Map<String, String> ifaceSrc = new LinkedHashMap<>();
        ifaceSrc.put(
                "com/android/systemui/power/feature/charginganimation/ChargingAnimationUI.java",
                "package com.android.systemui.power.feature.charginganimation;\n"
                        + "public class ChargingAnimationUI {\n"
                        + "    private Runnable forceDismissRunnable;\n"
                        + "    public void dismissOverlay() {}\n"
                        + "}\n");
        ifaceSrc.put(
                "com/android/systemui/power/feature/charginganimation/ChargingAnimationUI$forceDismissRunnable$3.java",
                "package com.android.systemui.power.feature.charginganimation;\n"
                        + "public class ChargingAnimationUI$forceDismissRunnable$3 implements Runnable {\n"
                        + "    @Override public void run() {}\n"
                        + "}\n");
        ifaceSrc.put(
                "com/android/systemui/power/view/ChargerNowBarView.java",
                "package com.android.systemui.power.view;\n"
                        + "public class ChargerNowBarView {}\n");
        ifaceSrc.put(
                "com/android/systemui/power/view/ChargerNowBarView$addOnChargerAnimationEndHandler$4.java",
                "package com.android.systemui.power.view;\n"
                        + "public class ChargerNowBarView$addOnChargerAnimationEndHandler$4 {\n"
                        + "    public Object invokeSuspend(Object obj) { return null; }\n"
                        + "}\n");
        ifaceSrc.put(
                "com/android/systemui/power/feature/charginganimation/MissingFieldUI.java",
                "package com.android.systemui.power.feature.charginganimation;\n"
                        + "public class MissingFieldUI {}\n");

        try (URLClassLoader loader = compileFixture(tempRoot.resolve("nb_iface"), ifaceSrc)) {
            Class<?> ui =
                    loader.loadClass(
                            "com.android.systemui.power.feature.charginganimation.ChargingAnimationUI");
            Class<?> card = loader.loadClass("com.android.systemui.power.view.ChargerNowBarView");
            Class<?> missingUi =
                    loader.loadClass(
                            "com.android.systemui.power.feature.charginganimation.MissingFieldUI");
            String uiDesc = DexSignatures.descriptor(ui);
            DexSignatures.Call dismissCall =
                    new DexSignatures.Call(10, uiDesc, "dismissOverlay", List.of(), "V", false);
            DexSignatures.Body runnableBody =
                    body(
                            "Lcom/android/systemui/power/feature/charginganimation/ChargingAnimationUI$forceDismissRunnable$3;",
                            "run",
                            List.of(),
                            "V",
                            "forceDismissOverlay: current=",
                            List.of(dismissCall));
            DexSignatures.Body coroutineBody =
                    body(
                            "Lcom/android/systemui/power/view/ChargerNowBarView$addOnChargerAnimationEndHandler$4;",
                            "invokeSuspend",
                            List.of("Ljava/lang/Object;"),
                            "Ljava/lang/Object;",
                            "addOnChargerAnimationEndHandler, call onChargerAnimationEnd()",
                            List.of(dismissCall));
            NowBarExtras.AnchorFinder finder =
                    anchors ->
                            anchors.contains("forceDismissOverlay: current=")
                                    ? List.of(runnableBody)
                                    : List.of(coroutineBody);
            List<Method> callbacks = NowBarExtras.resolveEndCallbacks(loader, ui, card, finder);
            check(
                    callbacks
                            .get(0)
                            .getDeclaringClass()
                            .getName()
                            .endsWith("ChargingAnimationUI$forceDismissRunnable$3"),
                    "Runnable-typed field must fall back to DEX anchor resolution");
            check(
                    callbacks
                            .get(1)
                            .getDeclaringClass()
                            .getName()
                            .endsWith("ChargerNowBarView$addOnChargerAnimationEndHandler$4"),
                    "Renumbered $4 coroutine must resolve via anchor");
            fails(
                    () -> NowBarExtras.resolveEndCallbacks(loader, missingUi, card, finder),
                    NoSuchFieldException.class,
                    "Missing forceDismissRunnable field must fail contract check");
        }
    }

    private static void verifyNowBarCardHierarchyDetection(Path tempRoot) throws Exception {
        Map<String, String> src = new LinkedHashMap<>();
        src.put(
                "com/samsung/android/app/facewidget/presentation/NowBarBriefCardView.java",
                "package com.samsung.android.app.facewidget.presentation;\n"
                        + "public class NowBarBriefCardView {}\n");
        src.put(
                "com/samsung/android/app/facewidget/presentation/NowBarMediaCardView.java",
                "package com.samsung.android.app.facewidget.presentation;\n"
                        + "public class NowBarMediaCardView {}\n");
        src.put(
                "com/samsung/android/app/facewidget/presentation/CustomBriefSub.java",
                "package com.samsung.android.app.facewidget.presentation;\n"
                        + "public class CustomBriefSub extends NowBarBriefCardView {}\n");
        src.put(
                "com/samsung/android/app/facewidget/utils/NowBarCardStackView.java",
                "package com.samsung.android.app.facewidget.utils;\n"
                        + "public class NowBarCardStackView {}\n");
        src.put(
                "com/samsung/android/app/sublauncher/presentation/view/nowbar/SubLauncherNowBarBriefCardView.java",
                "package com.samsung.android.app.sublauncher.presentation.view.nowbar;\n"
                        + "public class SubLauncherNowBarBriefCardView {}\n");
        src.put(
                "com/samsung/android/app/sublauncher/presentation/view/nowbar/SubLauncherNowBarMediaCardView.java",
                "package com.samsung.android.app.sublauncher.presentation.view.nowbar;\n"
                        + "public class SubLauncherNowBarMediaCardView {}\n");
        src.put(
                "com/samsung/android/app/sublauncher/presentation/view/nowbar/SubLauncherMediaSub.java",
                "package com.samsung.android.app.sublauncher.presentation.view.nowbar;\n"
                        + "public class SubLauncherMediaSub extends SubLauncherNowBarMediaCardView {}\n");
        src.put(
                "com/samsung/android/app/sublauncher/presentation/view/nowbar/SubLauncherNowBarCardStackView.java",
                "package com.samsung.android.app.sublauncher.presentation.view.nowbar;\n"
                        + "public class SubLauncherNowBarCardStackView {}\n");
        src.put(
                "com/samsung/android/app/sublauncher/presentation/view/nowbar/SubLauncherNowBarRootview.java",
                "package com.samsung.android.app.sublauncher.presentation.view.nowbar;\n"
                        + "public class SubLauncherNowBarRootview {}\n");

        try (URLClassLoader loader = compileFixture(tempRoot.resolve("cards"), src)) {
            check(
                    BlurAppearance.isNowBarCardType(
                            loader.loadClass(
                                    "com.samsung.android.app.facewidget.presentation.NowBarBriefCardView")),
                    "NowBarBriefCardView must be detected");
            check(
                    BlurAppearance.isNowBarCardType(
                            loader.loadClass(
                                    "com.samsung.android.app.facewidget.presentation.NowBarMediaCardView")),
                    "NowBarMediaCardView must be detected");
            check(
                    BlurAppearance.isNowBarCardType(
                            loader.loadClass(
                                    "com.samsung.android.app.facewidget.presentation.CustomBriefSub")),
                    "Subclass of NowBarCardView must be detected via superclass walk");
            check(
                    BlurAppearance.isNowBarCardType(
                            loader.loadClass(
                                    "com.samsung.android.app.sublauncher.presentation.view.nowbar.SubLauncherNowBarBriefCardView")),
                    "SubLauncherNowBarBriefCardView must be detected for Fold/Flip cover");
            check(
                    BlurAppearance.isNowBarCardType(
                            loader.loadClass(
                                    "com.samsung.android.app.sublauncher.presentation.view.nowbar.SubLauncherNowBarMediaCardView")),
                    "SubLauncherNowBarMediaCardView must be detected for Fold/Flip cover");
            check(
                    BlurAppearance.isNowBarCardType(
                            loader.loadClass(
                                    "com.samsung.android.app.sublauncher.presentation.view.nowbar.SubLauncherMediaSub")),
                    "Subclass of SubLauncherNowBarCardView must be detected via superclass walk");
            check(
                    !BlurAppearance.isNowBarCardType(
                            loader.loadClass(
                                    "com.samsung.android.app.facewidget.utils.NowBarCardStackView")),
                    "NowBarCardStackView must not be classified as a CardView");
            check(
                    !BlurAppearance.isNowBarCardType(
                            loader.loadClass(
                                    "com.samsung.android.app.sublauncher.presentation.view.nowbar.SubLauncherNowBarCardStackView")),
                    "SubLauncherNowBarCardStackView must not be classified as a CardView");
            check(
                    !BlurAppearance.isNowBarCardType(
                            loader.loadClass(
                                    "com.samsung.android.app.sublauncher.presentation.view.nowbar.SubLauncherNowBarRootview")),
                    "SubLauncherNowBarRootview must not be classified as a CardView");
            check(!BlurAppearance.isNowBarCardType(null), "Null view type must return false");
        }
    }

    private static void verifyUnlockBlurBoundaries(Path tempRoot) throws Exception {
        check(UnlockBlur.duringSwipe(true, true, 0f), "Swipe at 0 stays active");
        check(UnlockBlur.duringSwipe(true, true, 0.99f), "First drag frame stays active");
        check(!UnlockBlur.duringSwipe(true, true, 1f), "Progress 1 disables override");
        check(!UnlockBlur.duringSwipe(false, true, 0.5f), "Non-drag fade ignored");
        check(!UnlockBlur.duringSwipe(true, false, 0.5f), "Disabled setting ignored");
        check(!UnlockBlur.duringSwipe(true, true, Float.NaN), "NaN progress ignored");
        check(!UnlockBlur.duringSwipe(true, true, -0.1f), "Negative progress ignored");

        Map<String, String> src = new LinkedHashMap<>();
        src.put(
                "com/example/AlphaWrapperWithUpdate.java",
                "package com.example;\n"
                        + "public final class AlphaWrapperWithUpdate {\n"
                        + "    public void updateAlpha(float alpha) {}\n"
                        + "}\n");
        src.put(
                "com/example/AlphaWrapperInlined.java",
                "package com.example;\n"
                        + "public final class AlphaWrapperInlined {\n"
                        + "    public void registerListener(Object listener) {}\n"
                        + "}\n");
        try (URLClassLoader loader = compileFixture(tempRoot.resolve("unlock_blur_wrapper"), src)) {
            Class<?> withUpdate = loader.loadClass("com.example.AlphaWrapperWithUpdate");
            Class<?> inlined = loader.loadClass("com.example.AlphaWrapperInlined");
            Method found = UnlockBlur.resolveUpdateAlpha(withUpdate);
            check(
                    found != null && "updateAlpha".equals(found.getName()),
                    "UnlockBlur must resolve updateAlpha(float) when present");
            check(
                    UnlockBlur.resolveUpdateAlpha(inlined) == null,
                    "UnlockBlur must return null when updateAlpha(float) is inlined");
        }
    }

    private static void verifyNotificationBlurPolicyResolver(Path tempRoot) throws Exception {
        Map<String, String> src = new LinkedHashMap<>();
        src.put(
                "com/android/systemui/statusbar/notification/row/ExpandableNotificationRow.java",
                "package com.android.systemui.statusbar.notification.row;\n"
                        + "public class ExpandableNotificationRow {}\n");
        src.put(
                "noticolorpicker/NotificationColorPicker.java",
                "package noticolorpicker;\n"
                        + "import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow;\n"
                        + "public class NotificationColorPicker {\n"
                        + "    public static boolean isCustom(ExpandableNotificationRow row) { return false; }\n"
                        + "}\n");

        try (URLClassLoader loader = compileFixture(tempRoot.resolve("notif"), src)) {
            Class<?> row =
                    loader.loadClass(
                            "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow");
            String rowDesc = DexSignatures.descriptor(row);
            DexSignatures.Call colorizedCall =
                    new DexSignatures.Call(
                            4,
                            "Landroid/app/Notification;",
                            "isColorized",
                            List.of(),
                            "Z",
                            false);
            DexSignatures.Call customCall =
                    new DexSignatures.Call(
                            8,
                            "Lnoticolorpicker/NotificationColorPicker;",
                            "isCustom",
                            List.of(rowDesc),
                            "Z",
                            true);
            Method resolved =
                    NotificationBlurOptions.resolveCustomPolicy(
                            loader, row, List.of(colorizedCall, customCall));
            check(
                    resolved != null && resolved.getName().equals("isCustom"),
                    "NotificationColorPicker.isCustom must resolve from isBlurBackground calls");
            check(
                    NotificationBlurOptions.resolveCustomPolicy(loader, row, List.of(customCall))
                            == null,
                    "Missing isColorized call must disable notification blur policy");
            check(
                    NotificationBlurOptions.resolveCustomPolicy(
                                    loader, row, List.of(colorizedCall, customCall, customCall))
                            == null,
                    "Duplicate isCustom calls must fail closed");
        }
    }

    private static void verifyNowBriefStyleBoxBlurContract(Path tempRoot) throws Exception {
        Map<String, String> src = new LinkedHashMap<>();
        src.put(
                "com/samsung/android/genui/model/style/BaseStyle.java",
                "package com.samsung.android.genui.model.style;\n"
                        + "public class BaseStyle {}\n");
        src.put(
                "com/samsung/android/genui/kit/nodes/StyleBox.java",
                "package com.samsung.android.genui.kit.nodes;\n"
                        + "import android.content.Context;\n"
                        + "import android.view.View;\n"
                        + "import com.samsung.android.genui.model.style.BaseStyle;\n"
                        + "public final class StyleBox {\n"
                        + "    private final void updateBlur(View view, Context context, BaseStyle style, boolean supportBlur, Float radius) {}\n"
                        + "    public static void updateBlur$default(StyleBox self, View view, Context context, BaseStyle style, boolean supportBlur, Float radius, int mask, Object obj) {}\n"
                        + "}\n");

        try (URLClassLoader loader = compileFixture(tempRoot.resolve("stylebox_ok"), src)) {
            Class<?> style =
                    loader.loadClass("com.samsung.android.genui.model.style.BaseStyle");
            Method updateBlur = NowBriefFill.resolveStyleBoxUpdateBlur(loader, style);
            check("updateBlur".equals(updateBlur.getName()), "StyleBox.updateBlur must resolve");
        }

        Map<String, String> missing = new LinkedHashMap<>();
        missing.put(
                "com/samsung/android/genui/model/style/BaseStyle.java",
                src.get("com/samsung/android/genui/model/style/BaseStyle.java"));
        missing.put(
                "com/samsung/android/genui/kit/nodes/StyleBox.java",
                "package com.samsung.android.genui.kit.nodes;\n"
                        + "public final class StyleBox {}\n");
        try (URLClassLoader loader = compileFixture(tempRoot.resolve("stylebox_missing"), missing)) {
            Class<?> style =
                    loader.loadClass("com.samsung.android.genui.model.style.BaseStyle");
            fails(
                    () -> NowBriefFill.resolveStyleBoxUpdateBlur(loader, style),
                    NoSuchMethodException.class,
                    "Missing StyleBox.updateBlur must fail resolution");
        }

        check(!NowBriefFill.isBriefBlurView(null), "Outside updateBlur must not match null view");
        try {
            String value =
                    NowBriefFill.withUpdateBlur(
                            null,
                            () -> {
                                check(
                                        NowBriefFill.isBriefBlurView(null),
                                        "Thread must be marked active inside StyleBox.updateBlur");
                                NowBriefFill.withUpdateBlur(
                                        null,
                                        () -> {
                                            check(
                                                    NowBriefFill.isBriefBlurView(null),
                                                    "Nested StyleBox.updateBlur must stay active");
                                            return null;
                                        });
                                check(
                                        NowBriefFill.isBriefBlurView(null),
                                        "Outer StyleBox.updateBlur must stay active after inner exits");
                                return "ok";
                            });
            check("ok".equals(value), "withUpdateBlur must return callback value");
        } catch (Throwable error) {
            throw error instanceof Exception e ? e : new RuntimeException(error);
        }
        check(!NowBriefFill.isBriefBlurView(null), "Thread flag must clear after outer exit");

        boolean threw = false;
        try {
            NowBriefFill.withUpdateBlur(
                    null,
                    () -> {
                        throw new IllegalStateException("boom");
                    });
        } catch (IllegalStateException expected) {
            threw = true;
        } catch (Throwable other) {
            throw other instanceof Exception e ? e : new RuntimeException(other);
        }
        check(threw, "Exception from updateBlur body must propagate");
        check(!NowBriefFill.isBriefBlurView(null), "Thread flag must clear on exception");
        check(NowBarGlass.glassPreset(null, null) == null, "Null View glassPreset must return null");
    }

    private static Map<String, String> widgetClickBlockSources(boolean includeGridDispatch) {
        Map<String, String> src = new LinkedHashMap<>();
        src.put(
                "com/samsung/android/app/facewidget/complication/KeyguardComplicationWidgetContainer.java",
                "package com.samsung.android.app.facewidget.complication;\n"
                        + "import android.view.MotionEvent;\n"
                        + "import android.view.View;\n"
                        + "public final class KeyguardComplicationWidgetContainer {\n"
                        + "    public boolean dispatchTouchEvent(MotionEvent ev) { return false; }\n"
                        + "    public boolean containsTouchableRect(int x, int y) { return false; }\n"
                        + "    public boolean onTspEvent(View view, Object tsp) { return false; }\n"
                        + "}\n");
        src.put(
                "com/samsung/android/app/facewidget/complication/ComplicationContainer.java",
                "package com.samsung.android.app.facewidget.complication;\n"
                        + "import android.view.View;\n"
                        + "public final class ComplicationContainer {\n"
                        + "    public boolean containsTouchableRect(int x, int y) { return false; }\n"
                        + "    public boolean onTspEvent(View view, Object tsp) { return false; }\n"
                        + "}\n");
        src.put(
                "com/samsung/android/app/facewidget/complication/ComplicationWidgetPluginController.java",
                "package com.samsung.android.app.facewidget.complication;\n"
                        + "import android.view.View;\n"
                        + "public final class ComplicationWidgetPluginController {\n"
                        + "    public void dispatchTspEventToWidget(View view, int x, int y) {}\n"
                        + "}\n");
        src.put(
                "com/samsung/android/app/facewidget/complication/ComplicationManager.java",
                "package com.samsung.android.app.facewidget.complication;\n"
                        + "import android.view.ViewGroup;\n"
                        + "public final class ComplicationManager {\n"
                        + "    private ViewGroup container;\n"
                        + "    public boolean isInContentBounds(float x, float y) { return false; }\n"
                        + "}\n");
        src.put(
                "com/samsung/android/app/aodservice/common/grid/view/GridItemView.java",
                "package com.samsung.android.app.aodservice.common.grid.view;\n"
                        + "import android.view.MotionEvent;\n"
                        + "public final class GridItemView {\n"
                        + (includeGridDispatch
                                ? "    public boolean dispatchTouchEvent(MotionEvent ev) { return false; }\n"
                                : "")
                        + "}\n");
        return src;
    }

    private static void verifyWidgetClickBlockContracts(Path tempRoot) throws Exception {
        check(
                Arrays.asList(ExtrasPreferences.FLAGS).contains(WidgetClickBlock.KEY),
                "ExtrasPreferences.FLAGS missing WidgetClickBlock.KEY");
        for (int action : new int[] {0, 1, 2, 3, 211}) {
            check(
                    !WidgetClickBlock.shouldSuppressTouch(false, action),
                    "Widget clicks enabled must allow action " + action);
        }
        for (int action : new int[] {0, 1, 2, 211}) {
            check(
                    WidgetClickBlock.shouldSuppressTouch(true, action),
                    "Widget clicks disabled must suppress action " + action);
        }
        check(
                !WidgetClickBlock.shouldSuppressTouch(true, 3),
                "ACTION_CANCEL must still clean up gesture state");

        check(
                WidgetClickBlock.isLockscreenContainerName(WidgetClickBlock.KEYGUARD_CONTAINER),
                "KeyguardComplicationWidgetContainer must match lockscreen container check");
        check(
                WidgetClickBlock.isLockscreenContainerName(WidgetClickBlock.COMPLICATION_CONTAINER),
                "ComplicationContainer must match lockscreen container check");
        check(
                !WidgetClickBlock.isLockscreenContainerName(null)
                        && !WidgetClickBlock.isLockscreenContainerName("")
                        && !WidgetClickBlock.isLockscreenContainerName(
                                "com.samsung.android.app.facewidget.complication.ComplicationWidgetHostViewContainer")
                        && !WidgetClickBlock.isLockscreenContainerName(
                                "com.samsung.android.app.sublauncher.presentation.view.nowbar.SubLauncherNowBarRootview"),
                "Non-lockscreen complication classes must not match");

        try (URLClassLoader loader9 =
                compileFixture(tempRoot.resolve("wcb_9x"), widgetClickBlockSources(true))) {
            WidgetClickBlock.Targets targets9 = WidgetClickBlock.resolveTargets(loader9);
            check(
                    targets9.keyguardDispatchTouch() != null
                            && targets9.keyguardContainsTouchable() != null
                            && targets9.keyguardOnTsp().size() == 1,
                    "9.x KeyguardComplicationWidgetContainer targets must resolve");
            check(
                    targets9.complicationContainsTouchable() != null
                            && targets9.complicationOnTsp().size() == 1,
                    "9.x ComplicationContainer targets must resolve");
            check(
                    targets9.controllerDispatchTsp() != null,
                    "9.x dispatchTspEventToWidget must resolve");
            check(
                    targets9.managerInContentBounds() != null
                            && targets9.managerContainer() != null,
                    "9.x ComplicationManager bounds target must resolve");
            check(
                    targets9.gridItemDispatchTouch() != null,
                    "9.x GridItemView.dispatchTouchEvent must resolve");
        }

        try (URLClassLoader loader8 =
                compileFixture(tempRoot.resolve("wcb_80"), widgetClickBlockSources(false))) {
            WidgetClickBlock.Targets targets8 = WidgetClickBlock.resolveTargets(loader8);
            check(
                    targets8.keyguardDispatchTouch() != null
                            && targets8.keyguardContainsTouchable() != null
                            && targets8.keyguardOnTsp().size() == 1,
                    "8.0 KeyguardComplicationWidgetContainer targets must resolve");
            check(
                    targets8.complicationContainsTouchable() != null
                            && targets8.complicationOnTsp().size() == 1,
                    "8.0 ComplicationContainer targets must resolve");
            check(
                    targets8.controllerDispatchTsp() != null,
                    "8.0 dispatchTspEventToWidget must resolve");
            check(
                    targets8.managerInContentBounds() != null
                            && targets8.managerContainer() != null,
                    "8.0 ComplicationManager bounds target must resolve");
            check(
                    targets8.gridItemDispatchTouch() == null,
                    "8.0 fixture without GridItemView.dispatchTouchEvent must leave gridItemDispatchTouch null");
        }

        Map<String, String> hostSrc = new LinkedHashMap<>();
        hostSrc.put(
                "host/BaseHost.java",
                "package host;\n"
                        + "import android.appwidget.AppWidgetHostView;\n"
                        + "import android.content.Context;\n"
                        + "import android.view.MotionEvent;\n"
                        + "public class BaseHost extends AppWidgetHostView {\n"
                        + "    public BaseHost(Context c) { super(c); }\n"
                        + "    @Override public boolean dispatchTouchEvent(MotionEvent ev) { return false; }\n"
                        + "}\n");
        hostSrc.put(
                "host/SubHost.java",
                "package host;\n"
                        + "import android.content.Context;\n"
                        + "public class SubHost extends BaseHost {\n"
                        + "    public SubHost(Context c) { super(c); }\n"
                        + "}\n");
        hostSrc.put(
                "host/InterceptOnlyHost.java",
                "package host;\n"
                        + "import android.appwidget.AppWidgetHostView;\n"
                        + "import android.content.Context;\n"
                        + "import android.view.MotionEvent;\n"
                        + "public class InterceptOnlyHost extends AppWidgetHostView {\n"
                        + "    public InterceptOnlyHost(Context c) { super(c); }\n"
                        + "    @Override public boolean onInterceptTouchEvent(MotionEvent ev) { return false; }\n"
                        + "}\n");
        hostSrc.put(
                "host/PlainHost.java",
                "package host;\n"
                        + "import android.appwidget.AppWidgetHostView;\n"
                        + "import android.content.Context;\n"
                        + "public class PlainHost extends AppWidgetHostView {\n"
                        + "    public PlainHost(Context c) { super(c); }\n"
                        + "}\n");
        try (URLClassLoader hostLoader = compileFixture(tempRoot.resolve("wcb_hosts"), hostSrc)) {
            Class<?> baseHost = hostLoader.loadClass("host.BaseHost");
            Class<?> subHost = hostLoader.loadClass("host.SubHost");
            Class<?> interceptOnlyHost = hostLoader.loadClass("host.InterceptOnlyHost");
            Class<?> plainHost = hostLoader.loadClass("host.PlainHost");
            Method subDispatch = WidgetClickBlock.findHostTouchMethod(subHost, "dispatchTouchEvent");
            check(
                    subDispatch != null && subDispatch.getDeclaringClass() == baseHost,
                    "SubHost must resolve inherited BaseHost.dispatchTouchEvent");
            check(
                    WidgetClickBlock.findHostTouchMethod(interceptOnlyHost, "dispatchTouchEvent")
                            == null,
                    "InterceptOnlyHost dispatchTouchEvent must not walk into ViewGroup");
            Method intercept =
                    WidgetClickBlock.findHostTouchMethod(
                            interceptOnlyHost, "onInterceptTouchEvent");
            check(
                    intercept != null && intercept.getDeclaringClass() == interceptOnlyHost,
                    "InterceptOnlyHost onInterceptTouchEvent must resolve");
            check(
                    WidgetClickBlock.findHostTouchMethod(plainHost, "dispatchTouchEvent") == null
                            && WidgetClickBlock.findHostTouchMethod(
                                            plainHost, "onInterceptTouchEvent")
                                    == null,
                    "PlainHost must not hook ViewGroup touch methods");
        }
    }

    private static void verifyDigitAlignmentAndLabsContracts(Path tempRoot) throws Exception {
        check(
                DigitAlignmentFix.ZERO_SAMPLE.equals(
                        DigitAlignmentFix.chooseAlignmentSample(120f, 120f)),
                "Equal digit height must keep Samsung's single-zero sample");
        check(
                DigitAlignmentFix.ALL_DIGITS_SAMPLE.equals(
                        DigitAlignmentFix.chooseAlignmentSample(118f, 124f)),
                "Taller 1..9 digits must select full 0123456789 alignment sample");
        check(
                ClockBlurDelays.editorSettleDelayMs(false) == ClockBlurDelays.DEFAULT_EDITOR_SETTLE_MS
                        && ClockBlurDelays.editorSettleDelayMs(true)
                                == ClockBlurDelays.SHORT_EDITOR_SETTLE_MS,
                "Editor blur settle delay tiers must match configured bounds");
        check(
                LockStarClockBlur.effectiveSggActive(true, false)
                        && !LockStarClockBlur.effectiveSggActive(true, true)
                        && !LockStarClockBlur.effectiveSggActive(false, false)
                        && !LockStarClockBlur.effectiveSggActive(false, true),
                "LockStar SGG blocker bypass truth table incorrect");
        check(
                NowBarAodOption.resolveEntryValue(false, false, 1) == 1
                        && NowBarAodOption.resolveEntryValue(false, true, 0) == 0
                        && NowBarAodOption.resolveEntryValue(true, false, 1) == 0
                        && NowBarAodOption.resolveEntryValue(true, true, 0) == 1,
                "Now Bar AOD override resolution incorrect");

        Map<String, String> src = new LinkedHashMap<>();
        src.put(
                "com/samsung/android/uniform/widget/NonePaddingTextView.java",
                "package com.samsung.android.uniform.widget;\n"
                        + "import android.graphics.Rect;\n"
                        + "import android.graphics.Typeface;\n"
                        + "import android.text.TextPaint;\n"
                        + "public class NonePaddingTextView {\n"
                        + "    public boolean F;\n"
                        + "    public boolean J;\n"
                        + "    public String K = \"0\";\n"
                        + "    public int L = 1;\n"
                        + "    public final Rect d(TextPaint paint, boolean precise) { return new Rect(); }\n"
                        + "    public void setTypeface(Typeface tf) {}\n"
                        + "}\n");
        src.put(
                "aod/ClockBlurStateMachine.java",
                "package aod;\n"
                        + "public final class ClockBlurStateMachine {\n"
                        + "    public boolean p;\n"
                        + "}\n");
        src.put(
                "com/samsung/android/app/facewidget/pages/clock/blur/ClockBlurController.java",
                "package com.samsung.android.app.facewidget.pages.clock.blur;\n"
                        + "import aod.ClockBlurStateMachine;\n"
                        + "public final class ClockBlurController {\n"
                        + "    public ClockBlurStateMachine s = new ClockBlurStateMachine();\n"
                        + "    public final void e(boolean active) { s.p = active; }\n"
                        + "}\n");
        src.put(
                "aod/SettingKeyEntry.java",
                "package aod;\n"
                        + "import android.net.Uri;\n"
                        + "public final class SettingKeyEntry {\n"
                        + "    public String a;\n"
                        + "    public String b;\n"
                        + "    public Uri c;\n"
                        + "    public int a() { return 1; }\n"
                        + "}\n");
        src.put(
                "aod/SettingsCache.java",
                "package aod;\n"
                        + "public final class SettingsCache {\n"
                        + "    public SettingKeyEntry get(String key) { return null; }\n"
                        + "}\n");
        src.put(
                "com/samsung/android/app/aodservice/common/utils/settings/SettingsHelper.java",
                "package com.samsung.android.app.aodservice.common.utils.settings;\n"
                        + "import aod.SettingsCache;\n"
                        + "public final class SettingsHelper {\n"
                        + "    public SettingsCache cache;\n"
                        + "    public final boolean x() { return true; }\n"
                        + "}\n");
        src.put(
                "kr/Continuation.java",
                "package kr;\n"
                        + "public interface Continuation {}\n");
        src.put(
                "vu/DelayHelper.java",
                "package vu;\n"
                        + "import kr.Continuation;\n"
                        + "public final class DelayHelper {\n"
                        + "    public static Object n(long ms, Continuation c) { return null; }\n"
                        + "}\n");
        src.put(
                "og/Coordinator.java",
                "package og;\n"
                        + "public final class Coordinator {}\n");
        src.put(
                "og/PositionIdleLambda.java",
                "package og;\n"
                        + "import android.graphics.Rect;\n"
                        + "import kr.Continuation;\n"
                        + "public final class PositionIdleLambda implements Continuation {\n"
                        + "    public int label;\n"
                        + "    public Rect rect;\n"
                        + "    public final Coordinator coord;\n"
                        + "    public PositionIdleLambda(Coordinator c) { this.coord = c; }\n"
                        + "    public Object invokeSuspend(Object obj) { return null; }\n"
                        + "}\n");
        src.put(
                "a7/MergedLambda.java",
                "package a7;\n"
                        + "import kr.Continuation;\n"
                        + "public final class MergedLambda implements Continuation {\n"
                        + "    public final Object target;\n"
                        + "    public MergedLambda(Object target) { this.target = target; }\n"
                        + "}\n");

        try (URLClassLoader loader = compileFixture(tempRoot.resolve("six_fixes"), src)) {
            // 1. DigitAlignmentFix contract
            Class<?> textClass =
                    loader.loadClass("com.samsung.android.uniform.widget.NonePaddingTextView");
            String textDesc = DexSignatures.descriptor(textClass);
            Method measure = DigitAlignmentFix.findMeasureMethod(textClass);
            check(measure != null, "NonePaddingTextView measureDigitAlignmentBounds must be found");
            DexSignatures.Member fClip = new DexSignatures.Member(textDesc, "F", "Z");
            DexSignatures.Member fReady = new DexSignatures.Member(textDesc, "J", "Z");
            DexSignatures.Member fSample =
                    new DexSignatures.Member(textDesc, "K", "Ljava/lang/String;");
            DexSignatures.Member fLen = new DexSignatures.Member(textDesc, "L", "I");
            DexSignatures.Body measureBody =
                    new DexSignatures.Body(
                            textDesc,
                            "d",
                            List.of("Landroid/text/TextPaint;", "Z"),
                            "Landroid/graphics/Rect;",
                            0x11,
                            Map.of("0123456789", 10),
                            List.of(
                                    new DexSignatures.Read(1, fClip),
                                    new DexSignatures.Read(2, fReady),
                                    new DexSignatures.Read(8, fSample),
                                    new DexSignatures.Read(9, fLen)),
                            List.of(
                                    new DexSignatures.Write(3, fReady),
                                    new DexSignatures.Write(6, fSample),
                                    new DexSignatures.Write(7, fLen)),
                            List.of(
                                    new DexSignatures.Call(
                                            4,
                                            "Landroid/text/TextPaint;",
                                            "getTextPath",
                                            List.of(
                                                    "Ljava/lang/String;",
                                                    "I",
                                                    "I",
                                                    "F",
                                                    "F",
                                                    "Landroid/graphics/Path;"),
                                            "V",
                                            false),
                                    new DexSignatures.Call(
                                            5,
                                            "Landroid/graphics/RectF;",
                                            "height",
                                            List.of(),
                                            "F",
                                            false)));
            DigitAlignmentFix.Contract digitContract =
                    DigitAlignmentFix.resolve(textClass, measure, measureBody, loader);
            check(
                    digitContract != null
                            && "F".equals(digitContract.clipDigitForAlign().getName())
                            && "J".equals(digitContract.alignmentSampleReady().getName())
                            && "K".equals(digitContract.alignmentSampleText().getName())
                            && "L".equals(digitContract.alignmentSampleLength().getName())
                            && digitContract.setTypeface() != null,
                    "DigitAlignmentFix must resolve exact DEX read/write fields");

            // 2. LockStarClockBlur contract
            Class<?> blurController =
                    loader.loadClass(
                            "com.samsung.android.app.facewidget.pages.clock.blur.ClockBlurController");
            String ctrlDesc = DexSignatures.descriptor(blurController);
            DexSignatures.Body sggBody =
                    new DexSignatures.Body(
                            ctrlDesc,
                            "e",
                            List.of("Z"),
                            "V",
                            0x11,
                            Map.of(LockStarClockBlur.ANCHOR, 8),
                            List.of(
                                    new DexSignatures.Read(
                                            1,
                                            new DexSignatures.Member(
                                                    ctrlDesc,
                                                    "s",
                                                    "Laod/ClockBlurStateMachine;"))),
                            List.of(
                                    new DexSignatures.Write(
                                            2,
                                            new DexSignatures.Member(
                                                    "Laod/ClockBlurStateMachine;", "p", "Z"))),
                            List.of());
            LockStarClockBlur.Contract lockStarContract =
                    LockStarClockBlur.resolve(blurController, loader, anchors -> List.of(sggBody));
            check(
                    lockStarContract != null
                            && "e".equals(lockStarContract.setSggActive().getName())
                            && "s".equals(lockStarContract.stateMachine().getName())
                            && "p".equals(lockStarContract.sggActive().getName()),
                    "LockStarClockBlur must resolve controller setter and stateMachine field");

            // 3. NowBarAodOption contract
            Class<?> helperClass =
                    loader.loadClass(
                            "com.samsung.android.app.aodservice.common.utils.settings.SettingsHelper");
            String helperDesc = DexSignatures.descriptor(helperClass);
            DexSignatures.Body nowBarBody =
                    new DexSignatures.Body(
                            helperDesc,
                            "x",
                            List.of(),
                            "Z",
                            0x11,
                            Map.of(NowBarAodOption.SYSTEM_SETTING, 2),
                            List.of(),
                            List.of(),
                            List.of(
                                    new DexSignatures.Call(
                                            3,
                                            "Laod/SettingsCache;",
                                            "get",
                                            List.of("Ljava/lang/String;"),
                                            "Laod/SettingKeyEntry;",
                                            false),
                                    new DexSignatures.Call(
                                            4,
                                            "Laod/SettingKeyEntry;",
                                            "a",
                                            List.of(),
                                            "I",
                                            false)));
            NowBarAodOption.Contract nowBarContract =
                    NowBarAodOption.resolve(helperClass, loader, anchors -> List.of(nowBarBody));
            check(
                    nowBarContract != null
                            && "a".equals(nowBarContract.getIntValue().getName())
                            && "c".equals(nowBarContract.keyUri().getName()),
                    "NowBarAodOption must resolve SettingKeyEntry int reader and unique Uri field");

            // 4. ClockBlurDelays editor settle contract & continuation capture scoping
            DexSignatures.Body posIdleBody =
                    new DexSignatures.Body(
                            "Log/PositionIdleLambda;",
                            "invokeSuspend",
                            List.of("Ljava/lang/Object;"),
                            "Ljava/lang/Object;",
                            0x11,
                            Map.of(ClockBlurDelays.POSITION_IDLE_ANCHOR, 12),
                            List.of(
                                    new DexSignatures.Read(
                                            1,
                                            new DexSignatures.Member(
                                                    "Log/PositionIdleLambda;", "label", "I")),
                                    new DexSignatures.Read(
                                            2,
                                            new DexSignatures.Member(
                                                    "Log/PositionIdleLambda;",
                                                    "rect",
                                                    "Landroid/graphics/Rect;")),
                                    new DexSignatures.Read(
                                            3,
                                            new DexSignatures.Member(
                                                    "Log/PositionIdleLambda;",
                                                    "coord",
                                                    "Log/Coordinator;"))),
                            List.of(),
                            List.of(
                                    new DexSignatures.Call(
                                            10,
                                            "Lvu/DelayHelper;",
                                            "n",
                                            List.of("J", "Lkr/Continuation;"),
                                            "Ljava/lang/Object;",
                                            true)));
            ClockBlurDelays.EditorContract editorContract =
                    ClockBlurDelays.resolveEditorContract(loader, anchors -> List.of(posIdleBody));
            check(
                    editorContract != null
                            && "og.Coordinator".equals(editorContract.coordinator().getName())
                            && "n".equals(editorContract.delay().getName()),
                    "ClockBlurDelays editor contract must resolve coordinator class and delay target");
            Object coordinatorInstance =
                    editorContract.coordinator().getDeclaredConstructor().newInstance();
            Object directLambda =
                    loader.loadClass("og.PositionIdleLambda")
                            .getDeclaredConstructor(editorContract.coordinator())
                            .newInstance(coordinatorInstance);
            Class<?> mergedClass = loader.loadClass("a7.MergedLambda");
            Object mergedCoordinatorLambda =
                    mergedClass.getDeclaredConstructor(Object.class).newInstance(coordinatorInstance);
            Object mergedUnrelatedLambda =
                    mergedClass.getDeclaredConstructor(Object.class).newInstance("unrelated");
            check(
                    ClockBlurDelays.capturesCoordinator(directLambda, editorContract.coordinator()),
                    "Direct position-idle lambda must match coordinator capture");
            check(
                    ClockBlurDelays.capturesCoordinator(
                            mergedCoordinatorLambda, editorContract.coordinator()),
                    "R8-merged Object-field lambda holding coordinator must match");
            check(
                    !ClockBlurDelays.capturesCoordinator(
                            mergedUnrelatedLambda, editorContract.coordinator()),
                    "R8-merged Object-field lambda holding unrelated target must be ignored");
        }
    }

    public static void main(String[] args) throws Exception {
        Path tempRoot = Files.createTempDirectory("mod9-extras-contracts-");
        try {
            verifyNowBarExtrasEndCallbacks(tempRoot);
            verifyNowBarCardHierarchyDetection(tempRoot);
            verifyUnlockBlurBoundaries(tempRoot);
            verifyNotificationBlurPolicyResolver(tempRoot);
            verifyNowBriefStyleBoxBlurContract(tempRoot);
            verifyWidgetClickBlockContracts(tempRoot);
            verifyMediaWidgetFadeContracts();
            verifyWidgetBackgroundOptionsContracts(tempRoot);
            verifyDigitAlignmentAndLabsContracts(tempRoot);
            verifyLiveWallpaperBlurContracts(tempRoot);
            System.out.println("Mod9 extras contracts: " + checks + " checks passed");
        } finally {
            deleteTree(tempRoot);
        }
    }

    private static void verifyMediaWidgetFadeContracts() {
        check(
                MediaWidgetFade.normalizeAlpha(255.0f) == 1.0f,
                "Samsung's 255.0f alpha bug must clamp to 1.0f");
        check(MediaWidgetFade.normalizeAlpha(1.0f) == 1.0f, "Alpha 1.0f must stay 1.0f");
        check(MediaWidgetFade.normalizeAlpha(0.5f) == 0.5f, "Mid alpha must stay preserved");
        check(MediaWidgetFade.normalizeAlpha(0.0f) == 0.0f, "Zero alpha must stay 0.0f");
        check(MediaWidgetFade.normalizeAlpha(-5.0f) == 0.0f, "Negative alpha must clamp to 0.0f");
        check(MediaWidgetFade.normalizeAlpha(Float.NaN) == 0.0f, "NaN alpha must clamp to 0.0f");
        check(
                MediaWidgetFade.normalizeAlpha(Float.POSITIVE_INFINITY) == 0.0f,
                "Infinite alpha must clamp to 0.0f");
    }

    private static void verifyWidgetBackgroundOptionsContracts(Path tempRoot) throws Exception {
        Map<String, String> srcModern = new LinkedHashMap<>();
        srcModern.put(
                "com/samsung/android/clockpack/plugins/appwidget/SharedWidgetInfo.java",
                "package com.samsung.android.clockpack.plugins.appwidget;\n"
                        + "public class SharedWidgetInfo {\n"
                        + "    public String getComponentName() { return \"\"; }\n"
                        + "}\n");
        srcModern.put(
                "com/samsung/android/app/facewidget/complication/ComplicationWidgetBackgroundDecorator.java",
                "package com.samsung.android.app.facewidget.complication;\n"
                        + "import android.content.Context;\n"
                        + "import com.samsung.android.clockpack.plugins.appwidget.SharedWidgetInfo;\n"
                        + "public class ComplicationWidgetBackgroundDecorator {\n"
                        + "    private Context context;\n"
                        + "    private boolean notSupportBlurBg(SharedWidgetInfo info) { return false; }\n"
                        + "    private Integer getAODDimColor(String component) { return null; }\n"
                        + "}\n");
        try (URLClassLoader loaderModern = compileFixture(tempRoot.resolve("wbo_modern"), srcModern)) {
            WidgetBackgroundOptions.Targets modern =
                    WidgetBackgroundOptions.resolveTargets(loaderModern);
            check(
                    modern.excluded() != null && modern.component() != null && modern.dim() != null,
                    "Modern decorator must resolve both notSupportBlurBg and getAODDimColor");
        }

        Map<String, String> src80 = new LinkedHashMap<>();
        src80.put(
                "com/samsung/android/app/facewidget/complication/ComplicationWidgetBackgroundDecorator.java",
                "package com.samsung.android.app.facewidget.complication;\n"
                        + "import android.content.Context;\n"
                        + "public class ComplicationWidgetBackgroundDecorator {\n"
                        + "    private Context context;\n"
                        + "    private Integer getAODDimColor(String component) { return null; }\n"
                        + "}\n");
        try (URLClassLoader loader80 = compileFixture(tempRoot.resolve("wbo_80"), src80)) {
            WidgetBackgroundOptions.Targets targets80 =
                    WidgetBackgroundOptions.resolveTargets(loader80);
            check(
                    targets80.excluded() == null
                            && targets80.component() == null
                            && targets80.dim() != null,
                    "One UI 8.0 decorator must still resolve getAODDimColor without notSupportBlurBg");
        }

        src80.putAll(Map.of(
                "com/samsung/android/clockpack/plugins/appwidget/SharedWidgetInfo.java",
                srcModern.get("com/samsung/android/clockpack/plugins/appwidget/SharedWidgetInfo.java"),
                "com/samsung/android/app/facewidget/complication/ComplicationGridUIController.java",
                "package com.samsung.android.app.facewidget.complication;\n"
                        + "import com.samsung.android.clockpack.plugins.appwidget.SharedWidgetInfo;\n"
                        + "public class ComplicationGridUIController {\n"
                        + "    private android.content.Context context;\n"
                        + "    private boolean notSupportBlurBg(SharedWidgetInfo info) { return true; }\n"
                        + "}\n"));
        try (URLClassLoader gridLoader = compileFixture(tempRoot.resolve("wbo_80_grid"), src80)) {
            var split = WidgetBackgroundOptions.resolveTargets(gridLoader);
            check(split.excluded().getDeclaringClass() == split.exclusionContext().getDeclaringClass()
                            && split.dim().getDeclaringClass() == split.context().getDeclaringClass()
                            && split.context().getDeclaringClass() != split.excluded().getDeclaringClass(),
                    "8.0 camera and picture frame hooks need their own context owners");
        }

        Map<String, String> srcEmpty = new LinkedHashMap<>();
        srcEmpty.put(
                "com/samsung/android/app/facewidget/complication/ComplicationWidgetBackgroundDecorator.java",
                "package com.samsung.android.app.facewidget.complication;\n"
                        + "import android.content.Context;\n"
                        + "public class ComplicationWidgetBackgroundDecorator {\n"
                        + "    private Context context;\n"
                        + "}\n");
        try (URLClassLoader loaderEmpty = compileFixture(tempRoot.resolve("wbo_empty"), srcEmpty)) {
            fails(
                    () -> WidgetBackgroundOptions.resolveTargets(loaderEmpty),
                    NoSuchMethodException.class,
                    "Decorator missing both hooks must fail resolution");
        }
    }

    private static void verifyLiveWallpaperBlurContracts(Path tempRoot) throws Exception {
        check(
                LiveWallpaperBlur.effectiveWallpaperSupportsBlur(true, false)
                        && LiveWallpaperBlur.effectiveWallpaperSupportsBlur(true, true)
                        && LiveWallpaperBlur.effectiveWallpaperSupportsBlur(false, true)
                        && !LiveWallpaperBlur.effectiveWallpaperSupportsBlur(false, false),
                "WallpaperSupportsBlur truth table mismatch");
        check(
                LiveWallpaperBlur.shouldApplyWidgetFallback(false, null, null, true)
                        && !LiveWallpaperBlur.shouldApplyWidgetFallback(true, null, null, true)
                        && !LiveWallpaperBlur.shouldApplyWidgetFallback(false, "TYPE", null, true)
                        && !LiveWallpaperBlur.shouldApplyWidgetFallback(false, null, 1, true)
                        && !LiveWallpaperBlur.shouldApplyWidgetFallback(false, null, null, false),
                "3rd-party live wallpaper widget blur fallback truth table mismatch");
        check(
                EditorWallpaperSource.preferWindowBlurForPreview(true)
                        && !EditorWallpaperSource.preferWindowBlurForPreview(false),
                "Live SurfaceView preview must keep Window blur mode");
        Map<String, String> src = new LinkedHashMap<>();
        src.put(
                "com/samsung/android/lockscreen/editor/item/domain/entity/item/clock/WallpaperSupportsBlurData.java",
                "package com.samsung.android.lockscreen.editor.item.domain.entity.item.clock;\n"
                        + "public final class WallpaperSupportsBlurData {\n"
                        + "    private boolean wallpaperSupportsBlur;\n"
                        + "    public boolean getWallpaperSupportsBlur() { return wallpaperSupportsBlur; }\n"
                        + "    public boolean component1() { return wallpaperSupportsBlur; }\n"
                        + "    public void setWallpaperSupportsBlur(boolean v) { wallpaperSupportsBlur = v; }\n"
                        + "}\n");
        src.put(
                "com/samsung/android/lockscreen/editor/item/domain/entity/profile/sublauncher/SubProfileData.java",
                "package com.samsung.android.lockscreen.editor.item.domain.entity.profile.sublauncher;\n"
                        + "public final class SubProfileData {\n"
                        + "    public void setWallpaperSupportsBlur(boolean v) {}\n"
                        + "}\n");
        src.put(
                "aod/SubBlurCtrl.java",
                "package aod;\n"
                        + "public final class SubBlurCtrl {\n"
                        + "    public final boolean a(int clockType, boolean blur, boolean supportsBlur, boolean minBat) {\n"
                        + "        return supportsBlur && blur && !minBat;\n"
                        + "    }\n"
                        + "}\n");
        src.put(
                "com/samsung/android/app/facewidget/complication/BlurEffectManager.java",
                "package com.samsung.android.app.facewidget.complication;\n"
                        + "import android.content.Context;\n"
                        + "public final class BlurEffectManager {\n"
                        + "    private Context context;\n"
                        + "    private boolean musicExpanded;\n"
                        + "    private Object lastAppliedWidgetBlurType;\n"
                        + "    private Integer lastAppliedClockColor;\n"
                        + "    private double lastWallpaperBrightness;\n"
                        + "    public final void changeBlurType(int clockColor) {}\n"
                        + "    private final void applyBlurTypeIfNeeded(int clockColor, double brightness) {}\n"
                        + "}\n");

        try (URLClassLoader loader = compileFixture(tempRoot.resolve("live_blur"), src)) {
            LiveWallpaperBlur.EditorContract editorContract =
                    LiveWallpaperBlur.resolveEditorGates(loader);
            check(
                    editorContract != null
                            && editorContract.getSupportsBlur() != null
                            && editorContract.component1() != null
                            && editorContract.setSupportsBlur() != null
                            && editorContract.setSubProfileSupportsBlur() != null,
                    "Editor live wallpaper blur gates must resolve");

            DexSignatures.Body subBody =
                    body(
                            "Laod/SubBlurCtrl;",
                            "a",
                            List.of("I", "Z", "Z", "Z"),
                            "Z",
                            LiveWallpaperBlur.SUB_BLUR_ANCHOR,
                            List.of());
            Method subGate =
                    LiveWallpaperBlur.resolveSubLauncherGate(loader, anchors -> List.of(subBody));
            check(
                    subGate != null && "a".equals(subGate.getName()),
                    "SubLauncherClockBlurController wallpaper blur gate must resolve structurally");
            check(
                    LiveWallpaperBlur.resolveSubLauncherGate(loader, anchors -> List.of()) == null,
                    "Absent SubLauncher gate must return null cleanly");
            fails(
                    () ->
                            LiveWallpaperBlur.resolveSubLauncherGate(
                                    loader, anchors -> List.of(subBody, subBody)),
                    NoSuchMethodException.class,
                    "Ambiguous SubLauncher blur gate must fail closed");

            LiveWallpaperBlur.WidgetFallbackContract widgetContract =
                    LiveWallpaperBlur.resolveWidgetFallback(loader);
            check(
                    widgetContract != null
                            && "changeBlurType".equals(widgetContract.changeBlurType().getName())
                            && "applyBlurTypeIfNeeded"
                                    .equals(widgetContract.applyBlurTypeIfNeeded().getName()),
                    "BlurEffectManager fallback contract must resolve");
        }

        // One UI 9.5 AODService_v80 removed the Context field from BlurEffectManager.
        Map<String, String> oneUi95Src = new LinkedHashMap<>();
        oneUi95Src.put(
                "com/samsung/android/app/facewidget/complication/BlurEffectManager.java",
                "package com.samsung.android.app.facewidget.complication;\n"
                        + "public final class BlurEffectManager {\n"
                        + "    private boolean musicExpanded;\n"
                        + "    private Object lastAppliedWidgetBlurType;\n"
                        + "    private Integer lastAppliedClockColor;\n"
                        + "    private double lastWallpaperBrightness;\n"
                        + "    public final void changeBlurType(int clockColor) {}\n"
                        + "    private final void applyBlurTypeIfNeeded(int clockColor, double brightness) {}\n"
                        + "}\n");
        try (URLClassLoader loader = compileFixture(tempRoot.resolve("live_blur_oneui95"), oneUi95Src)) {
            LiveWallpaperBlur.WidgetFallbackContract widgetContract =
                    LiveWallpaperBlur.resolveWidgetFallback(loader);
            check(
                    widgetContract != null
                            && widgetContract.context() == null
                            && "changeBlurType".equals(widgetContract.changeBlurType().getName())
                            && "applyBlurTypeIfNeeded"
                                    .equals(widgetContract.applyBlurTypeIfNeeded().getName()),
                    "Contextless BlurEffectManager fallback contract must resolve on One UI 9.5");
        }

        // Absent classes must degrade cleanly to null without throwing
        try (URLClassLoader empty =
                compileFixture(tempRoot.resolve("live_blur_empty"), Map.of("x/Dummy.java", "package x; public class Dummy {}"))) {
            check(
                    LiveWallpaperBlur.resolveEditorGates(empty) == null,
                    "Missing editor blur classes must return null");
            check(
                    LiveWallpaperBlur.resolveWidgetFallback(empty) == null,
                    "Missing BlurEffectManager must return null");
        }
    }

}

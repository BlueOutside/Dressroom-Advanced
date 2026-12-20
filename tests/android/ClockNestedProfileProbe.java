package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Resources;
import android.os.Bundle;
import android.util.AttributeSet;
import android.widget.FrameLayout;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.lang.reflect.Method;
import java.util.List;

/** Real provider classes in an isolated window; no saved profile or wallpaper writes. */
public final class ClockNestedProfileProbe {
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    static void run(Context context, AndroidProbeActivity.Scene scene) throws Exception {
        checks = 0;
        Context nativeContext = context.createPackageContext("com.samsung.android.app.aodservice",
                Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
        ClassLoader loader = nativeContext.getClassLoader();
        String prefix = "com.samsung.android.uniform.widget.clock.";
        Class<?> worldType = Class.forName(prefix + "WorldClockView", false, loader);
        Class<?> cityType = Class.forName(prefix + "CityClockView", false, loader);
        ViewGroup world = (ViewGroup) worldType.getConstructor(Context.class, AttributeSet.class)
                .newInstance(nativeContext, null);
        ViewGroup city = (ViewGroup) cityType.getConstructor(Context.class, AttributeSet.class)
                .newInstance(nativeContext, null);
        check(ClockProfileOwner.resolve(city) == city, "Standalone City inherited another clock");
        FrameLayout intermediate = new FrameLayout(context);
        world.addView(intermediate);
        intermediate.addView(city);
        check(ClockProfileOwner.resolve(city) == world, "City did not resolve its World owner");
        check(ClockProfileOwner.fontRenderers(world).equals(List.of(city)),
                "World renderer selection included unrelated container content");

        Bundle owner = new Bundle(); owner.putString("probe", "world");
        Bundle own = new Bundle(); own.putString("probe", "city");
        VariableFonts.configure(world, owner);
        VariableFonts.configure(city, own);
        Method settings = VariableFonts.class.getDeclaredMethod("settings", View.class, VariableFonts.Profile.class);
        settings.setAccessible(true);
        check(settings.invoke(null, city, null) == owner, "City font overrode the World profile");
        VariableFonts.configure(world, null);
        check(settings.invoke(null, city, null) == null, "Cleared World retained inherited font settings");

        Resources base = context.getResources();
        Context dateContext = new ContextWrapper(context) {
            final Resources resources = new Resources(base.getAssets(), base.getDisplayMetrics(), base.getConfiguration()) {
                @Override public String getResourceEntryName(int id) {
                    return id == 1001 ? "common_date" : super.getResourceEntryName(id);
                }
            };
            @Override public Resources getResources() { return resources; }
        };
        TextView date = new TextView(dateContext); date.setId(1001); city.addView(date);
        DateEffects.preview(city, false, 100, 100, 0f);
        DateEffects.preview(world, true, 100, 100, 0f);
        DateEffects.apply(city);
        check(date.getVisibility() == View.GONE, "Child date update undid World Hide date");
        DateEffects.preview(world, false, 100, 100, 0f);
        DateEffects.apply(city);
        check(date.getVisibility() == View.VISIBLE, "Child date failed to restore with World");

        intermediate.removeView(city);
        check(ClockProfileOwner.resolve(city) == city, "Detached City retained its former World");
        check(ClockProfileOwner.fontRenderers(world).isEmpty(), "Detached City remained a World renderer");
        VariableFonts.configure(city, own);
        check(settings.invoke(null, city, null) == own, "Standalone City could not use its own profile");
        intermediate.addView(city);
        VariableFonts.configure(world, owner);
        check(settings.invoke(null, city, null) == owner, "Reparented City used stale standalone settings");
        check(ClockProfileOwner.resolve(world) == world, "World inherited a child profile");
        var bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(android.graphics.Color.WHITE);
        var encoded = new java.io.ByteArrayOutputStream();
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, encoded);
        bitmap.recycle();
        Bundle depth = new Bundle(); depth.putBoolean("depthEnabled", true);
        depth.putByteArray("depthMask", encoded.toByteArray());
        Method applyDepth = RuntimeClockHooks.class.getDeclaredMethod("applyDepth", View.class, Bundle.class);
        applyDepth.setAccessible(true); applyDepth.invoke(null, city, depth);
        check(!DepthEffects.hasSubject(city), "City layout refresh duplicated the World depth entry");
        verifyModule(nativeContext, city);
        DateEffects.clearPreview(world); DateEffects.clearPreview(city);
        VariableFonts.configure(world, null); VariableFonts.configure(city, null);
        System.out.println("Nested clock profile ownership: " + checks + " checks passed");
    }

    private static void verifyModule(Context context, ViewGroup city) throws Exception {
        Class<?> type = Class.forName("com.samsung.android.uniform.widget.clock.ModuleClockView",
                false, context.getClassLoader());
        ViewGroup wrapper = (ViewGroup) type.getConstructor(Context.class, AttributeSet.class)
                .newInstance(context, null);
        check(ModuleClockBinding.renderer(wrapper) == wrapper, "Empty module selected a renderer");
        var cacheField = ModuleClockBinding.class.getDeclaredField("bindings");
        cacheField.setAccessible(true);
        Object binding = ((ClassValue<?>) cacheField.get(null)).get(type);
        var field = ModuleClockBinding.class.getDeclaredField("renderer");
        field.setAccessible(true);
        java.lang.reflect.Field nativeField = (java.lang.reflect.Field) field.get(binding);
        check(nativeField != null, "Native module renderer field did not resolve");
        ViewGroup previous = (ViewGroup) city.getParent();
        previous.removeView(city);
        Object old = nativeField.get(wrapper);
        try {
            nativeField.set(wrapper, city);
            check(ModuleClockBinding.renderer(wrapper) == wrapper, "Detached module renderer accepted");
            wrapper.addView(city);
            check(ModuleClockBinding.renderer(wrapper) == city, "Mounted native module renderer missed");
            verifyModuleFont(context, wrapper, city);
            check(ModuleClockBinding.renderer(city) == city, "Ordinary City was unwrapped");
            wrapper.removeView(city);
            previous.addView(city);
            check(ModuleClockBinding.renderer(wrapper) == wrapper, "Reparented renderer retained old module");
        } finally {
            if (city.getParent() == wrapper) wrapper.removeView(city);
            if (city.getParent() == null) previous.addView(city);
            nativeField.set(wrapper, old);
        }
    }

    private static void verifyModuleFont(Context context, View wrapper, View city) throws Exception {
        ClockBinding binding = ClockBinding.of(city);
        var storedField = ClockBinding.class.getDeclaredField("font"); storedField.setAccessible(true);
        var nativeIdField = ClockBinding.class.getDeclaredField("nativeFontId"); nativeIdField.setAccessible(true);
        var stored = (java.lang.reflect.Field) storedField.get(binding);
        var nativeId = (java.lang.reflect.Field) nativeIdField.get(binding);
        Object previousFont = stored.get(city), previousOuter = stored.get(wrapper);
        int previousId = nativeId == null ? 0 : nativeId.getInt(city);
        int previousOuterId = nativeId == null ? 0 : nativeId.getInt(wrapper);
        Class<?> fontType = Class.forName("com.samsung.android.clockpack.plugins.clock.ClockFontData",
                false, context.getClassLoader());
        Object selected = fontType.getConstructor().newInstance();
        fontType.getMethod("setFontType", int.class).invoke(selected, 803);
        try {
            stored.set(city, selected); stored.set(wrapper, null);
            if (nativeId != null) { nativeId.setInt(city, 803); nativeId.setInt(wrapper, 0); }
            check(binding.font(wrapper) == selected, "Module's empty outer font hid the saved profile");
            check(binding.fontId(wrapper) == 803, "Module read font zero instead of the rendered font");
            Object stale = fontType.getConstructor().newInstance();
            stored.set(wrapper, stale);
            check(binding.font(wrapper) == selected, "Module selected stale outer transition data");
            check(binding.font(city) == selected, "Direct native font access changed");
        } finally {
            stored.set(city, previousFont); stored.set(wrapper, previousOuter);
            if (nativeId != null) {
                nativeId.setInt(city, previousId); nativeId.setInt(wrapper, previousOuterId);
            }
        }
    }
}

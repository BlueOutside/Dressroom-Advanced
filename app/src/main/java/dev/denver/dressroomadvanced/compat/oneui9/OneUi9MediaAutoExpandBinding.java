package dev.denver.dressroomadvanced;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Resolves the native One UI 9 media expansion state and wake callback. */
final class OneUi9MediaAutoExpandBinding {
    private static final String CARD_CLASS =
            "com.samsung.android.app.facewidget.presentation.NowBarMediaCardView";
    private static final String NOW_BAR_ITEM_CLASS =
            "com.android.systemui.plugins.keyguardstatusview.NowBarItem";
    private static final String STATE_VIEW_MODEL_CLASS =
            "com.samsung.android.app.facewidget.presentation.MediaExpandStateViewModel";
    private static final String UPDATE_CALLBACK =
            "Lcom/android/systemui/plugins/keyguardstatusview/PluginKeyguardStatusCallback;";
    private static final String WAKE_ANCHOR = "startedWakingUp";

    record Contract(
            Method cardAttached,
            Method cardItemUpdated,
            Method wakeStarted,
            Method updateUseCaseGetter,
            Method setExpanded) {}

    private OneUi9MediaAutoExpandBinding() {}

    static String cardClassName() {
        return CARD_CLASS;
    }

    static Contract resolve(ClassLoader loader)
            throws ReflectiveOperationException, IOException {
        Class<?> card = Class.forName(CARD_CLASS, false, loader);
        Method cardAttached = card.getDeclaredMethod("onAttachedToWindow");
        cardAttached.setAccessible(true);
        Method cardItemUpdated = resolveCardItemUpdate(card, loader);

        Method updateUseCaseGetter =
                card.getMethod("getUpdateNowBarMediaExpandStateUseCase");
        Class<?> updateUseCase = updateUseCaseGetter.getReturnType();
        Method setExpanded = resolveExpansionSetter(updateUseCase);

        Class<?> stateViewModel = Class.forName(STATE_VIEW_MODEL_CLASS, false, loader);
        Method wakeStarted = resolveWakeCallback(stateViewModel);
        return new Contract(
                cardAttached, cardItemUpdated, wakeStarted, updateUseCaseGetter, setExpanded);
    }

    private static Method resolveCardItemUpdate(Class<?> card, ClassLoader loader) {
        try {
            Class<?> itemType = Class.forName(NOW_BAR_ITEM_CLASS, false, loader);
            List<Method> matches = new ArrayList<>();
            for (Method method : card.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers())
                        || method.getReturnType() != void.class
                        || !java.util.Arrays.equals(
                                method.getParameterTypes(),
                                new Class<?>[] {itemType, Integer.class})) {
                    continue;
                }
                boolean bindsNowBarActions =
                        DexSignatures.body(method).calls().stream()
                                .anyMatch(
                                        call ->
                                                NOW_BAR_ITEM_CLASS.replace('.', '/').equals(
                                                        call.owner().substring(1, call.owner().length() - 1))
                                                        && "getActions".equals(call.name())
                                                        && call.parameters().isEmpty());
                if (bindsNowBarActions) matches.add(method);
            }
            if (matches.size() != 1) return null;
            Method update = matches.get(0);
            update.setAccessible(true);
            return update;
        } catch (ReflectiveOperationException | IOException | LinkageError unavailable) {
            // Media item updates are optional; attach and wake callbacks remain sufficient.
            return null;
        }
    }

    private static Method resolveExpansionSetter(Class<?> updateUseCase)
            throws ReflectiveOperationException, IOException {
        List<Method> matches = new ArrayList<>();
        for (Method method : updateUseCase.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers())
                    || method.getReturnType() != void.class
                    || !java.util.Arrays.equals(
                            method.getParameterTypes(), new Class<?>[] {boolean.class, boolean.class})) {
                continue;
            }
            boolean notifiesSystemUi =
                    DexSignatures.body(method).calls().stream()
                            .anyMatch(
                                    call ->
                                            !call.isStatic()
                                                    && UPDATE_CALLBACK.equals(call.owner())
                                                    && "onMusicItemExpaned".equals(call.name())
                                                    && "V".equals(call.result())
                                                    && call.parameters().equals(List.of("Z")));
            if (notifiesSystemUi) matches.add(method);
        }
        if (matches.size() != 1) {
            throw new NoSuchMethodException(
                    "Unique native media expansion setter not found on " + updateUseCase.getName());
        }
        Method setter = matches.get(0);
        setter.setAccessible(true);
        return setter;
    }

    private static Method resolveWakeCallback(Class<?> stateViewModel)
            throws ReflectiveOperationException, IOException {
        List<Method> matches = new ArrayList<>();
        for (Method method : stateViewModel.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers())
                    || method.getReturnType() != void.class
                    || method.getParameterCount() != 0) {
                continue;
            }
            if (DexSignatures.body(method, Set.of(WAKE_ANCHOR))
                    .anchors()
                    .containsKey(WAKE_ANCHOR)) {
                matches.add(method);
            }
        }
        if (matches.size() != 1) {
            throw new NoSuchMethodException(
                    "Unique media view-model wake callback not found on "
                            + stateViewModel.getName());
        }
        Method wake = matches.get(0);
        wake.setAccessible(true);
        return wake;
    }
}

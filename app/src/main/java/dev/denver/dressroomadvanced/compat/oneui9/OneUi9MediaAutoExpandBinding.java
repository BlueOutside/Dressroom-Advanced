package dev.denver.dressroomadvanced;

import android.view.View;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Resolves the native One UI 9 Now Bar media-card expansion path. */
final class OneUi9MediaAutoExpandBinding {
    private static final String CARD_CLASS =
            "com.samsung.android.app.facewidget.presentation.NowBarMediaCardView";
    private static final String NOW_BAR_ITEM_CLASS =
            "com.android.systemui.plugins.keyguardstatusview.NowBarItem";
    private static final String STACK_CLASS =
            "com.samsung.android.app.facewidget.utils.NowBarCardStackView";
    private static final String VIEW_MODEL_CLASS =
            "com.samsung.android.app.facewidget.presentation.NowBarCardViewModel";
    private static final String STATE_VIEW_MODEL_CLASS =
            "com.samsung.android.app.facewidget.presentation.MediaExpandStateViewModel";
    private static final String UPDATE_CALLBACK_CLASS =
            "com.android.systemui.plugins.keyguardstatusview.PluginKeyguardStatusCallback";
    private static final String WAKE_ANCHOR = "startedWakingUp";

    record Contract(
            Method cardAttached,
            Method cardItemUpdated,
            Method wakeStarted,
            Class<?> stackClass,
            Method stackTopCard,
            Method stackOnChangeListener,
            Class<?> viewModelClass,
            Field viewModelExpansionState,
            Method nativeExpansionTransition) {}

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

        Class<?> stack = Class.forName(STACK_CLASS, false, loader);
        Method stackTopCard = stack.getMethod("getTopCard");
        if (stackTopCard.getReturnType() != View.class) {
            throw new NoSuchMethodException("Now Bar stack top-card contract changed");
        }
        Method stackOnChangeListener = stack.getMethod("getOnChangeListener");
        if (stackOnChangeListener.getParameterCount() != 0) {
            throw new NoSuchMethodException("Now Bar stack listener contract changed");
        }
        Method setExpandedCardState = stack.getMethod("setExpandedCardState", boolean.class);

        Class<?> viewModel = Class.forName(VIEW_MODEL_CLASS, false, loader);
        Field expansionState = resolveExpansionStateField(viewModel);
        Class<?> mediaCallback = Class.forName(UPDATE_CALLBACK_CLASS, false, loader);
        Method nativeExpansionTransition =
                resolveNativeExpansionTransition(
                        viewModel, stack, setExpandedCardState, mediaCallback);

        Class<?> stateViewModel;
        try {
            stateViewModel = Class.forName(STATE_VIEW_MODEL_CLASS, false, loader);
        } catch (ClassNotFoundException obfuscated) {
            // One UI 9.5 hides MediaExpandStateViewModel behind obfuscation; fall back to
            // the signature-based resolver RuntimeClockHooks already uses for that class.
            stateViewModel = OneUi95MediaCollapse.viewModel(loader);
        }
        Method wakeStarted = resolveWakeCallback(stateViewModel);
        return new Contract(
                cardAttached,
                cardItemUpdated,
                wakeStarted,
                stack,
                stackTopCard,
                stackOnChangeListener,
                viewModel,
                expansionState,
                nativeExpansionTransition);
    }

    private static Method resolveCardItemUpdate(Class<?> card, ClassLoader loader) {
        try {
            Class<?> itemType = Class.forName(NOW_BAR_ITEM_CLASS, false, loader);
            List<Method> matches = new ArrayList<>();
            for (Method method : card.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers())
                        || method.getReturnType() != void.class
                        || !Arrays.equals(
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

    static Field resolveListenerViewModelField(Class<?> listenerType, Class<?> viewModel)
            throws NoSuchFieldException {
        List<Field> matches = new ArrayList<>();
        for (Class<?> type = listenerType; type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && field.getType() == viewModel) {
                    matches.add(field);
                }
            }
        }
        if (matches.size() != 1) {
            throw new NoSuchFieldException(
                    "Expected one Now Bar listener reference to its view model, found "
                            + matches.size());
        }
        Field field = matches.get(0);
        field.setAccessible(true);
        return field;
    }

    private static Field resolveExpansionStateField(Class<?> viewModel)
            throws NoSuchFieldException {
        List<Field> matches = new ArrayList<>();
        for (Class<?> type = viewModel; type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || !field.getType().isEnum()) continue;
                Object[] constants = field.getType().getEnumConstants();
                boolean hasExpanded = false;
                boolean hasCollapsed = false;
                for (Object constant : constants) {
                    String name = ((Enum<?>) constant).name();
                    hasExpanded |= "EXPANDED".equals(name);
                    hasCollapsed |= "COLLAPSED".equals(name);
                }
                if (hasExpanded && hasCollapsed) matches.add(field);
            }
        }
        if (matches.size() != 1) {
            throw new NoSuchFieldException(
                    "Expected one Now Bar expanded/collapsed state field, found "
                            + matches.size());
        }
        Field field = matches.get(0);
        field.setAccessible(true);
        return field;
    }

    private static Method resolveNativeExpansionTransition(
            Class<?> viewModel, Class<?> stack, Method stackExpandedSetter, Class<?> mediaCallback)
            throws ReflectiveOperationException, IOException {
        String stackDescriptor = DexSignatures.descriptor(stack);
        String callbackDescriptor = DexSignatures.descriptor(mediaCallback);
        List<Method> matches = new ArrayList<>();
        for (Method method : viewModel.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers())
                    || method.getReturnType() != void.class
                    || !Arrays.equals(
                            method.getParameterTypes(),
                            new Class<?>[] {boolean.class, boolean.class})) {
                continue;
            }
            boolean updatesNativeStack = false;
            boolean updatesSystemUiExpandMode = false;
            for (DexSignatures.Call call : DexSignatures.body(method).calls()) {
                updatesNativeStack |=
                        !call.isStatic()
                                && stackDescriptor.equals(call.owner())
                                && stackExpandedSetter.getName().equals(call.name())
                                && call.parameters().equals(List.of("Z"))
                                && "V".equals(call.result());
                updatesSystemUiExpandMode |=
                        !call.isStatic()
                                && callbackDescriptor.equals(call.owner())
                                && "setNowBarExpandMode".equals(call.name())
                                && call.parameters()
                                        .equals(
                                                List.of(
                                                        "Z",
                                                        "J",
                                                        "Landroid/animation/Animator$AnimatorListener;"))
                                && "V".equals(call.result());
            }
            if (updatesNativeStack && updatesSystemUiExpandMode) matches.add(method);
        }
        if (matches.size() != 1) {
            throw new NoSuchMethodException(
                    "Expected one native Now Bar state transition, found " + matches.size());
        }
        Method transition = matches.get(0);
        transition.setAccessible(true);
        return transition;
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

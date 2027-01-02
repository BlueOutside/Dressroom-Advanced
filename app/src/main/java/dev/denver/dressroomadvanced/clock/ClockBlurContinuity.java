package dev.denver.dressroomadvanced;

import android.animation.ValueAnimator;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Keep geometry fresh without committing native animation endpoints early. */
final class ClockBlurContinuity {
    private ClockBlurContinuity() {}

    private static final String DASHBOARD_FADE = "startDashBoardBlurOnAnimation: Starting blur animation";
    private record Fade(Field animator, boolean dashboard) {}
    private record AlphaContract(
            Method applyAlpha, Field targetAlpha, Field revealAnimator, Field dashboardAnimator) {}

    private static final Map<Class<?>, AlphaContract> alphaContracts =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<Object> submittingManager = new ThreadLocal<>();
    private static final ThreadLocal<View> dynamicTick = new ThreadLocal<>();

    static int revealTextAlpha(int targetAlpha, float fraction) {
        float clamped = Float.isFinite(fraction) ? Math.max(0f, Math.min(1f, fraction)) : 1f;
        return Math.round(127f + (targetAlpha - 127f) * clamped);
    }

    static Object enterSubmit(Object manager) {
        Object previous = submittingManager.get();
        submittingManager.set(manager);
        return previous;
    }

    static void exitSubmit(Object previous) {
        if (previous == null) submittingManager.remove();
        else submittingManager.set(previous);
    }

    static boolean isBackgroundRevealing(Object manager) {
        if (manager == null) return false;
        AlphaContract contract = alphaContracts.get(manager.getClass());
        if (contract == null || contract.revealAnimator == null) return false;
        try {
            return contract.revealAnimator.get(manager) instanceof ValueAnimator reveal
                    && reveal.isRunning();
        } catch (IllegalAccessException | RuntimeException ignored) {
            return false;
        }
    }

    static boolean isRevealing(Object manager) {
        if (isBackgroundRevealing(manager)) return true;
        if (manager == null) return false;
        AlphaContract contract = alphaContracts.get(manager.getClass());
        if (contract == null) return false;
        try {
            if (contract.dashboardAnimator != null
                    && contract.dashboardAnimator.get(manager) instanceof ValueAnimator dash
                    && dash.isRunning()) return true;
        } catch (IllegalAccessException | RuntimeException ignored) {
        }
        return false;
    }

    static void syncLiveTextAlpha(View clock, ClockBlurRetryBinding binding) {
        if (clock == null || binding == null || binding.enabled == null
                || !clock.isAttachedToWindow() || !clock.isShown()
                || ClockBlurMotion.returning(clock)) return;
        try {
            syncManagerTextAlpha(clock, binding.manager.get(clock), binding.enabled);
        } catch (IllegalAccessException | RuntimeException ignored) {
        }
    }

    static void syncManagerTextAlpha(View clock, Object manager, Method enabledReader) {
        if (manager == null || enabledReader == null
                || (clock != null && ClockBlurMotion.returning(clock))) return;
        AlphaContract contract = alphaContracts.get(manager.getClass());
        if (contract == null || contract.targetAlpha == null || isRevealing(manager)) return;
        try {
            if (!Boolean.TRUE.equals(enabledReader.invoke(manager))) return;
            contract.applyAlpha.invoke(manager, contract.targetAlpha.getInt(manager));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    static void install(DressroomModule module, ClockBlurRetryBinding binding)
            throws ReflectiveOperationException, java.io.IOException {
        Class<?> manager = binding.submit.getDeclaringClass();
        Map<Method, Fade> fades = new java.util.LinkedHashMap<>();
        var submitCalls = DexSignatures.body(binding.submit).calls();
        String managerType = DexSignatures.descriptor(manager);
        for (Method method : manager.getDeclaredMethods()) {
            if (method.getReturnType() != void.class || method.getParameterCount() != 0) continue;
            boolean submitted = submitCalls.stream()
                    .anyMatch(call -> call.owner().equals(managerType)
                            && call.name().equals(method.getName()) && call.parameters().isEmpty());
            if (!submitted) continue;
            var body = DexSignatures.body(method, Set.of(DASHBOARD_FADE));
            boolean animates =
                    body.calls().stream()
                            .anyMatch(
                                    call ->
                                            call.owner().equals("Landroid/animation/ValueAnimator;")
                                                    && call.name().equals("ofFloat"));
            if (animates) {
                Field animator = body.uniqueRead(DexSignatures.descriptor(manager),
                        "Landroid/animation/ValueAnimator;", null).field(manager.getClassLoader());
                fades.put(method, new Fade(animator, body.anchors().containsKey(DASHBOARD_FADE)));
            }
        }
        if (fades.isEmpty() || fades.size() > 2) throw new NoSuchMethodException("Ambiguous blur fade entries");
        Field dashboardAnimator = fades.values().stream().filter(Fade::dashboard)
                .map(Fade::animator).findFirst().orElse(null);
        Field revealAnimator = fades.values().stream().filter(fade -> !fade.dashboard)
                .map(Fade::animator).findFirst().orElse(null);
        try (HookTransaction alpha = new HookTransaction()) {
            installLiveAlpha(module, manager, submitCalls, revealAnimator, dashboardAnimator, binding, alpha);
            alpha.commit();
        } catch (ReflectiveOperationException | java.io.IOException | RuntimeException error) {
            module.report("Optional live clock blur alpha sync unavailable", error);
        }
        try (HookTransaction hooks = new HookTransaction()) {
            for (Map.Entry<Method, Fade> entry : fades.entrySet()) {
                Method fade = entry.getKey();
                Fade state = entry.getValue();
                hooks.add(module.hook(fade).setId("dressroom-advanced.clock-continuous-blur")
                        .intercept(chain -> {
                            Object source = chain.getThisObject();
                            if (!state.dashboard && dynamicTick.get() != null) {
                                try {
                                    if (binding.clock(source) == dynamicTick.get()) return null;
                                } catch (ReflectiveOperationException ignored) {
                                }
                            }
                            if (state.dashboard) {
                                try {
                                    if (ClockBlurMotion.returning(binding.clock(source))
                                            && state.animator.get(source) instanceof ValueAnimator previous
                                            && previous.isStarted()) return null;
                                } catch (ReflectiveOperationException | RuntimeException error) {
                                    DressroomModule.note("Seconds-view blur fade state", error);
                                }
                            }
                            Object result = chain.proceed();
                            try {
                                ClockBlurAlignment.awaitAnimator(binding.clock(source),
                                        (ValueAnimator) state.animator.get(source));
                            } catch (ReflectiveOperationException | RuntimeException error) {
                                DressroomModule.note("Native clock fade alignment", error);
                            }
                            return result;
                        })::unhook);
                HookPreparation.deoptimize(fade, module::deoptimize);
            }
            hooks.commit();
        }
        try {
            ClockBlurColors.install(module, binding);
        } catch (ReflectiveOperationException | RuntimeException | java.io.IOException | LinkageError error) {
            module.report("Optional native clock path-color correction unavailable", error);
        }
        if (!module.inEditorProcess()) try {
            ClockBlurMotion.install(module, binding);
        } catch (ReflectiveOperationException | RuntimeException | java.io.IOException error) {
            module.report("Optional moving clock blur unavailable", error);
        }
        try {
            installAodTickSteady(module, binding);
        } catch (ReflectiveOperationException | RuntimeException | java.io.IOException error) {
            module.report("Optional AOD minute-tick blur stability unavailable", error);
        }
        android.util.Log.i(DressroomModule.TAG, "Continuous native clock blur installed");
    }

    private static void installAodTickSteady(DressroomModule module, ClockBlurRetryBinding binding)
            throws ReflectiveOperationException, java.io.IOException {
        Class<?> strategy = binding.strategy.getType();
        Method transition = NativeContract.findMethod(
                strategy, null, void.class, int.class, android.widget.ImageView.class);
        ClockBlurBinding owner = ClockBlurBinding.resolve(binding.manager.getDeclaringClass());
        ClassLoader loader=strategy.getClassLoader();
        Class<?> clockType=ClockBlurRetryBinding.absClockView(binding.manager.getDeclaringClass());
        java.util.List<Method> ticks=new java.util.ArrayList<>();
        for(var body:DexSignatures.find(loader,Set.of("onTimeChanged : ")))
            if(body.owner().equals(DexSignatures.descriptor(clockType)) && body.parameters().size()==1
                    && body.result().equals("V")) ticks.add(body.method(loader));
        try (HookTransaction hooks = new HookTransaction()) {
            if(ticks.size()==1) {
                Method tick=ticks.get(0);
                hooks.add(module.hook(tick).setId("dressroom-advanced.dynamic-minute-blur-owner")
                        .intercept(chain->{
                            View clock=(View)chain.getThisObject(),previous=dynamicTick.get();
                            if (VideoDepthBlur.ready(clock) || readySurface(clock, binding, owner))
                                dynamicTick.set(clock);
                            try { return chain.proceed(); }
                            finally { if(previous==null) dynamicTick.remove();else dynamicTick.set(previous); }
                        })::unhook);
                HookPreparation.deoptimize(tick, module::deoptimize);
            }
            hooks.add(module.hook(transition)
                    .setId("dressroom-advanced.aod-steady-minute-blur")
                    .intercept(chain -> {
                        try {
                            View clock = owner.clock(chain.getThisObject());
                            if (ClockBlurMotion.inAod(clock) || dynamicTick.get()==clock) return null;
                        } catch (ReflectiveOperationException | RuntimeException ignored) {
                        }
                        return chain.proceed();
                    })::unhook);
            HookPreparation.deoptimize(transition, module::deoptimize);
            hooks.commit();
        }
    }

    private static boolean readySurface(View clock, ClockBlurRetryBinding binding,
            ClockBlurBinding owner) {
        if (clock == null || !clock.isAttachedToWindow() || !clock.isShown()) return false;
        try {
            Object manager = binding.manager.get(clock);
            if (manager == null || binding.enabled == null
                    || !Boolean.TRUE.equals(binding.enabled.invoke(manager))) return false;
            Object strategy = binding.strategy.get(manager);
            if (strategy == null || !(owner.host.invoke(strategy) instanceof View host)
                    || !host.isShown() || MediaBlurHost.requestedAlpha(host) <= 0f) return false;
            return EditorBlurCapture.readySurface(host)
                    || (BlurAppearance.hasWindowDrawable(host)
                        && host.getBackground().getAlpha() > 0
                        && BlurAppearance.visibleWindowRequest(BlurAppearance.nativeRequest(host)));
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    private static void installLiveAlpha(DressroomModule module, Class<?> manager,
            java.util.List<DexSignatures.Call> calls, Field revealAnimator,
            Field dashboardAnimator, ClockBlurRetryBinding binding,
            HookTransaction hooks) throws ReflectiveOperationException, java.io.IOException {
        String owner = DexSignatures.descriptor(manager);
        Set<Method> methods = new java.util.HashSet<>();
        for (var call : calls) {
            if (!call.isStatic() && call.owner().equals(owner) && call.result().equals("V")
                    && call.parameters().equals(java.util.List.of("I"))) {
                Method candidate = call.method(manager.getClassLoader());
                if (DexSignatures.body(candidate).calls().stream().anyMatch(bodyCall ->
                        bodyCall.owner().equals("Landroid/widget/TextView;")
                                && bodyCall.name().equals("setTextColor")
                                && bodyCall.parameters().equals(java.util.List.of("I"))))
                    methods.add(candidate);
            }
        }
        if (methods.size() != 1) return;
        Method alpha = methods.iterator().next();
        Field targetAlpha = resolveTargetAlpha(manager, binding.collect, binding.submit);
        alphaContracts.put(manager,
                new AlphaContract(alpha, targetAlpha, revealAnimator, dashboardAnimator));
        if (dashboardAnimator == null && (revealAnimator == null || targetAlpha == null)) return;
        hooks.add(module.hook(alpha).setId("dressroom-advanced.seconds-return-blur-alpha")
                .intercept(chain -> {
                    Object source = chain.getThisObject();
                    Integer value = null;
                    try {
                        if (dashboardAnimator != null
                                && ClockBlurMotion.hasReturningClock()
                                && ClockBlurMotion.returning(binding.clock(source))
                                && dashboardAnimator.get(source) instanceof ValueAnimator fade
                                && fade.isRunning()
                                && fade.getAnimatedValue() instanceof Number current) {
                            value = current.intValue();
                        } else if (revealAnimator != null
                                && targetAlpha != null
                                && submittingManager.get() == source
                                && revealAnimator.get(source) instanceof ValueAnimator reveal
                                && reveal.isRunning()
                                && reveal.getAnimatedValue() instanceof Number fraction) {
                            value = revealTextAlpha(targetAlpha.getInt(source), fraction.floatValue());
                        }
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        DressroomModule.note("Clock moving blur alpha", error);
                    }
                    return value == null || value.equals(chain.getArg(0)) ? chain.proceed()
                            : chain.proceed(new Object[] {value});
                })::unhook);
        HookPreparation.deoptimize(alpha, module::deoptimize);
    }

    private static Field resolveTargetAlpha(Class<?> manager, Method collect, Method submit) {
        try {
            String owner = DexSignatures.descriptor(manager);
            var field = DexSignatures.body(submit).uniqueRead(owner, "I", null);
            if (DexSignatures.body(collect).reads().stream()
                    .noneMatch(read -> read.field().equals(field)))
                return null;
            return field.field(manager.getClassLoader());
        } catch (ReflectiveOperationException | java.io.IOException | RuntimeException unavailable) {
            return null;
        }
    }

    static void beforeDraw(View clock) {
        ClockBlurMotion.beforeDraw(clock);
    }

    static boolean retaining(View clock) {
        return ClockBlurMotion.retaining(clock);
    }

    static void forget(View clock) {
        ClockBlurMotion.forget(clock);
    }
}

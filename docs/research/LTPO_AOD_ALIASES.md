# LTPO AOD analysis aliases, 2026-12-03

Applied through JADX MCP to AOD 8.9.66.1, One UI 9, Android 17. All 52 calls succeeded:
9 classes, 25 methods and 18 fields. The state-machine source and tick method were
fetched again after clearing the decompiler cache to verify alias retention.

These are analysis coordinates, never production lookup strings. Raw fields below
use JADX's original displayed names; the method declarations/source comments also
retain the original short DEX names. Do not copy these into runtime hooks.

| Kind | Original analysis coordinate | Semantic alias |
| --- | --- | --- |
| class | `aod.EnumC0669p7` | `aod.AodLifecycleState` |
| class | `aod.C0522l8` | `aod.AodTimeTickTimer` |
| class | `aod.C0631o6` | `aod.AodSelfMoveTickSchedule` |
| class | `aod.InterfaceC0329g0` | `aod.AodTickSchedule` |
| class | `aod.C0224d5` | `aod.AodTickScheduleResult` |
| class | `aod.C0484k8` | `aod.AodTickAlarmInfo` |
| class | `aod.InterfaceC0558m7` | `aod.AodStateParticipant` |
| class | `aod.b54` | `aod.LiveClockDriverController` |
| method | `com.samsung.android.app.aodservice.AODStateMachine.m15071a` | `isIdle` |
| method | `com.samsung.android.app.aodservice.AODStateMachine.m15072b` | `isOutsideIdleOrStandby` |
| method | `com.samsung.android.app.aodservice.AODStateMachine.m15073c` | `requestStateTransition` |
| method | `com.samsung.android.app.aodservice.AODStateMachine.m15074d` | `dispatchServicePolicy` |
| method | `aod.AodLifecycleState.m9163a` | `canTransitionTo` |
| method | `aod.AodLifecycleState.m9164b` | `isPreparingOrRunning` |
| method | `aod.AodLifecycleState.m9165c` | `isPreparingRunningOrCharging` |
| method | `aod.AodTimeTickTimer.m7301a` | `scheduleNextAlarm` |
| method | `aod.AodTickSchedule.mo4907H` | `nextTick` |
| method | `aod.AodTickSchedule.mo4908g0` | `describeSchedule` |
| method | `aod.AodTickSchedule.m4906s` | `formatSecondsOfDay` |
| method | `aod.AodStateParticipant.mo5571f` | `onAodStateChanged` |
| method | `aod.AodStateParticipant.mo5567a` | `onAodServicePolicyChanged` |
| method | `aod.AODClockViewModel.m9621c` | `setLiveClockState` |
| method | `aod.AODClockViewModel.m9622d` | `setLiveClockVisibilityForReason` |
| field | `com.samsung.android.app.aodservice.AODStateMachine.f39000a` | `powerManager` |
| field | `com.samsung.android.app.aodservice.AODStateMachine.f39001b` | `participants` |
| field | `com.samsung.android.app.aodservice.AODStateMachine.f39002c` | `pendingTransitions` |
| field | `com.samsung.android.app.aodservice.AODStateMachine.f39003d` | `dispatchingTransition` |
| field | `com.samsung.android.app.aodservice.AODStateMachine.f39004e` | `currentState` |
| field | `aod.AodTickScheduleResult.f6179a` | `reason` |
| field | `aod.AodTickScheduleResult.f6180b` | `nextSecondOfDay` |
| field | `aod.AodTickScheduleResult.f6181c` | `liveClockState` |
| field | `aod.AodTickAlarmInfo.f16565o` | `alarmTimeMillis` |
| field | `aod.AodTickAlarmInfo.f16566p` | `reason` |
| field | `aod.AodTickAlarmInfo.f16567q` | `flags` |
| field | `aod.AodSelfMoveTickSchedule.f21638p` | `nextSelfMoveSecond` |
| field | `aod.AodSelfMoveTickSchedule.f21639q` | `intervalSeconds` |
| method | `com.samsung.android.uniform.manager.ViewPositionControllerManager.m16799b` | `getAodFinalPosition` |
| method | `com.samsung.android.uniform.manager.ViewPositionControllerManager.m16803f` | `registerPositionListener` |
| method | `com.samsung.android.uniform.manager.ViewPositionControllerManager.m16808k` | `updatePositionsAndNotify` |
| class | `aod.l29` | `aod.AodPositionUpdateListener` |
| method | `aod.AbstractC0964x1.m13099P` | `setLowFrequencyDrivenModeAsync` |
| method | `aod.AbstractC0964x1.m13098O` | `setFullscreenHlpmMode` |
| method | `com.samsung.android.app.aodservice.AlwaysOnDisplayEx.m15102w` | `startDreamSession` |
| method | `com.samsung.android.app.aodservice.AlwaysOnDisplayEx.m15078C` | `startAodIfPolicyAllows` |
| method | `com.samsung.android.app.aodservice.AlwaysOnDisplayEx.m15100u` | `stopDreamSession` |
| method | `com.samsung.android.app.aodservice.AlwaysOnDisplayEx.m15098s` | `dispatchAodTrigger` |
| method | `aod.AODUiController.m5569d` | `attachAodView` |
| method | `aod.AODUiController.m5573h` | `detachAodView` |
| field | `com.samsung.android.app.aodservice.AlwaysOnDisplayEx.f39014I` | `needsAodClockTransition` |
| field | `com.samsung.android.app.aodservice.AlwaysOnDisplayEx.f39020O` | `linearDozeAmount` |
| field | `com.samsung.android.app.aodservice.AlwaysOnDisplayEx.f39041n` | `dreamSessionStarted` |
| field | `com.samsung.android.app.aodservice.AlwaysOnDisplayEx.f39047t` | `isDozing` |
| field | `com.samsung.android.app.aodservice.AlwaysOnDisplayEx.f39046s` | `displayState` |

R8-merged classes such as t37, C0485k9 and bd4 were deliberately not given a
single-purpose class name: they contain unrelated implementations. The tick
interface methods can still be named semantically across their implementations.

See [the LTPO AOD investigation](LTPO_AOD.md) for evidence, contracts and limits.

## Position dispatch follow-up

Four further MCP rename calls succeeded on the same reference project:

| Kind | Original analysis coordinate | Semantic alias |
| --- | --- | --- |
| method | `com.samsung.android.uniform.manager.ViewPositionControllerManager.m16801d` | `notifyComponentPositionUpdated` |
| field | `com.samsung.android.uniform.manager.ViewPositionControllerManager.f42744a` | `context` |
| field | `com.samsung.android.uniform.manager.ViewPositionControllerManager.f42750g` | `componentListeners` |
| field | `com.samsung.android.uniform.manager.ViewPositionControllerManager.f42749f` | `positionControllers` |

These join the earlier registration, final-position getter, batch dispatcher and
listener-interface aliases. Xrefs and controller-before-listener order informed
the [native position observer](AOD_POSITION_UPDATES.md); runtime uses DEX contracts.


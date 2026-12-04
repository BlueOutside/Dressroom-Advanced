# LTPO/full-screen AOD investigation, 2026-12-03

## Scope and evidence

JADX MCP is loaded with reference AOD 8.9.66.1, versionCode 896601000,
targetSdk 37, One UI 9. This pass used class/method bodies, interface dispatch,
cross-references, semantic renames and smali where an empty callback mattered.
It also compared the current module's media, graphical depth and AOD helpers.
No device settings, wallpaper, installed module or production code were changed.

The [52 analysis aliases](LTPO_AOD_ALIASES.md) are recorded separately. Private
source snapshots are under `.build/research/ltpo-aod/`, outside version control.
The state machine and tick method were refetched after clearing JADX's source
cache to verify the renamed symbols. Findings below are confirmed for this APK;
proposals are marked separately. This pass does not establish panel refresh
rates, measured power consumption or compatibility with every other provider.

## Four different kinds of state

| State | Native owner | What it represents |
| --- | --- | --- |
| AOD session lifecycle | AODStateMachine and AodStateParticipant | Whether the plugin is preparing, starting, running, ending or in standby. |
| Physical display | AlwaysOnDisplayEx.dispatchAodTrigger; MODManager.onDisplayChanged | OFF=1, ON=2, DOZE=3, DOZE_SUSPEND=4. |
| Animation/interaction | PluginAODImpl.setIsDozing and onDozeAmountChanged; FaceWidget clock setters | Boolean mode plus fractional progress; these are distinct from the physical display. |
| UI/content policy | AODPolicyFactory, AODPolicy and AODUIPolicy | Wallpaper/ambient path, standalone versus reused clock, hardware clock, touch/new-notification/sleep policy. |

A SCREEN_OFF broadcast alone cannot identify the current combination. Neither
does a positive fullscreen capability prove that wallpaper is currently shown.
Brightness, touch, notification and charging reasons also have independent owners.

The main ordered lifecycle path is:

```mermaid
flowchart LR
    IDLE --> PRE_PROCESSING --> STARTING --> STARTED --> RUN
    RUN --> ENDING --> ENDED --> STANDBY
    STANDBY --> PRE_PROCESSING
    STANDBY --> STARTING
```

This is the principal path, not the entire transition graph. CHARGING and IDLE
are also unconditional target states in AodLifecycleState.canTransitionTo.
PRE_PROCESSING from IDLE is rejected when PowerManager is interactive; it is
also accepted from STANDBY or CHARGING. STARTING accepts PRE_PROCESSING,
ENDED or STANDBY. The enum and its synthetic switch map were both inspected.

AODStateMachine.requestStateTransition queues reentrant requests, assigns the
new state before calling participants, and drains subsequent requests after
dispatch. A plugin state hook can run before later participants have changed
their views. It is not automatically a final-layout notification.

The helper renamed isOutsideIdleOrStandby really excludes only those two
states. It includes ending/ended states and must not be interpreted as RUN.

## Dream session and clock ownership

PluginAODImpl.onDreamingStarted forwards the SystemUI root/configuration to
AlwaysOnDisplayEx.startDreamSession. That method binds the root, configures
monitors, position callbacks, display policy and native LFD votes.
onDreamingStopped calls stopDreamSession, which clears callbacks, timers,
listeners and executors and restores display votes. These are session lifetime
boundaries, not notifications for every individual hidden AOD frame.

AODPolicyFactory.makeUIPolicy sets mNeedClockContainer=false when fullscreen
AOD is supported and FaceWidgetController.isLockAmbientEnabled is true.
AODClockViewModel then does not construct its standalone AODClockContainer.
The lock-ambient path instead uses the FaceWidget infrastructure. A mod must
follow the actual holder/host and screen identity, not assume a second clock
exists or remains the owner throughout every AOD mode.

The existing [clock ownership map](CLOCK_OWNERSHIP_MAP.md) and
[layer handoffs](CLOCK_LAYER_HANDOFFS.md) describe the separate page/font/blur
handoffs. This pass confirms why the policy layer must be included with those.

## Doze callbacks: useful boundaries and a false lead

PluginAODImpl.setIsDozing(boolean, boolean) updates plugin mode, detaches AOD
presentation on false, and forwards to FaceWidgetViewModel.setDozing. The
second argument is unused in this implementation.

onDozeAmountChanged(float linear, float eased) records linear progress. Its
attachment-completion work runs when the changed linear amount reaches 1.0;
it does not animate all clock/widget properties on each eased frame itself.
The view-side doze setters and SystemUI routes remain necessary for live fades.
Clock depth already uses a native view fraction through DepthAodBlend; this is
existing support, not a new feature from this pass.

**PluginAODImpl.setDozeScreenState(int,int) is empty.** Smali confirms that its
entire body is return-void. An exact method match is insufficient evidence of a
working display-state callback on this APK. Physical display changes instead
arrive in dispatchAodTrigger's display event and update LiveClock, MODManager
and AlwaysOnDisplayEx.displayState.

No claim is made that the same callback is empty in other APKs.

## Update cadence and low-frequency display control

AodTimeTickTimer.scheduleNextAlarm uses an AodTickSchedule to choose the next
wall-clock second, rounds to whole seconds and calls AlarmManager.setExact
with the AOD_TIME_TICK tag. It handles timezone/DST changes and a reserved
time in the future after the clock moves backwards. It is not a continuous
frame callback. Ordinary scheduling defaults to the next minute unless a debug
tick interval is explicitly set.

The hardware-clock path composes additional schedules. AodSelfMoveTickSchedule
can select a self-move event, defaulting to a ten-minute interval in the UI
controller. This is a hardware-path maintenance interval, not proof that every
fullscreen clock moves only once per ten minutes. The tick-result reason and
the physical display mode are separate values.

Tick dispatch in AODUiController also updates positions, clock time, touch
regions and selected brightness/configuration work. Replacing the complete
tick with a cached bitmap would discard more than a glyph change. Prefer
coalescing the module's own geometry/blur work after the relevant native update.

There is a separate low-frequency-driven (LFD) control path:

- startDreamSession submits `client=aod scope=lpm fix=1` on the gated path,
  and `client=aod scope=normal scalability=6` for fullscreen AOD.
- stopDreamSession restores the corresponding fix/scalability values to 0.
- setLowFrequencyDrivenModeAsync dispatches RunnableC0851u1 case 0, which
  forwards the string to the panel/panel1 vrr_lfd node through Samsung's wrapper.
- A separate runnable branch selects lpm fix=1 or fix=2 by clock group.
- setFullscreenHlpmMode selects a platform-specific HLPM sysfs/property path;
  its Qualcomm branch differs from the property-based alternative.

These are observed Samsung control strings, not documented Hz mappings. There
is no basis here to interpret scalability=6 as 6 Hz, or to force a driver value
as a generic animation optimization. No driver node/property was written.

## Hardware LiveClock is a restricted path

AODPolicyFactory distinguishes seamless, LiveClock, self-move, delayed
LiveClock, tap-to-show and other policies. They are not synonyms for LTPO.

The inspected native eligibility helper requires Category.AOD, a positive
LiveClock version and clock group 2, and rejects direct boot/home-key-only
conditions. The broader processing path includes analog hand asset extraction;
it is not a general offload API for arbitrary TextViews, blur, widgets or video.

LiveClockDriverController maintains pending commands, per-command display
eligibility, bounded retries and short wake locks. Its wrapper eventually calls
AODManager.setLiveClockCommand. Partial-HLPM scan handling has separate version
6/7 checks and reason/region state. AODClockViewModel's visibility method also
maintains a hide-reason bitmask, so clearing one reason does not clear others.

Potential custom analog-hand assets deserve a separate experiment. It would
first need exact supported command/asset contracts and native teardown, rather
than extending this mechanism to all our custom UI.

## Burn-in position: a better synchronization boundary

ViewPositionControllerManager.getAodFinalPosition(component, boolean) obtains
component-specific positions. updatePositionsAndNotify deduplicates underlying
controllers, calls their updatePosition methods, then invokes registered
onPositionUpdated listeners. Xrefs include AOD tick dispatch and the UI update
path. PluginAODImpl.getZigzagPosition exposes the selected native offset and can
retain the last offset while a controller reports its in-progress condition.

This offers a native notification after position updates. It is better evidence
of changed geometry than a fixed wake delay. Keep clock/widget/Now Bar offsets
distinct: they need not all use the same controller. A depth mask remains in
wallpaper coordinates; only its mapping into a moved UI host should change.
Do not move the subject with the clock or remove native burn-in movement.

## Opportunities compared with the current module

These are design candidates, not newly reproduced bugs or implemented features.

| Candidate | Existing support | Improvement this pass motivates |
| --- | --- | --- |
| Shared ambient state coordinator | LiveCoverController already observes physical display changes and retains frames; MediaCoverWakefulness tracks wake/panel doze; WallpaperAod observes wallpaper settings. | Share per-display session, display, fraction and wallpaper policy, while preserving distinct events. Avoid repeated independent settings reads and conflicting cleanup. |
| Native position-driven depth/blur invalidation | Live wallpaper mapping and graphical frame consumers already exist. | Recompute affected host transforms once after position callbacks, retaining the mask and native movement. Validate separate content and external blur hosts. |
| Quieter settled AOD | GraphicalDepthClient slows to 250 ms polling after a 1500 ms transition; GraphicalDepthCadence releases high-cadence requests. | Gate polling on source changes/actual visible display state, sleep completely while hidden, and resume through one invalidation. The current 4 Hz poll is not measured panel Hz or a demonstrated battery cost. |
| Per-element ambient transition styling | DepthAodBlend and separate AOD widget appearance already exist. | Extend native-fraction styling to additional elements using explicit awake/ambient endpoints; preserve full-opacity/readability policy where selected. Avoid another clock animator. |
| Ambient diagnostics in Studio | Status currently records versions and bounded capability observations. | Add a local snapshot distinguishing display state, plugin dozing, session and wallpaper permission, so similar-looking black/hidden states are distinguishable. |
| Native analog asset customization | Hardware LiveClock is already Samsung's restricted mechanism. | Investigate hand assets independently; no general animated-AOD/offload promise. |

The first two are the strongest foundation work. A shared state snapshot should
support UNKNOWN values and per-display ownership; it must not replace every
native flag with one dozing Boolean. Hidden-display suspend should retain only
the valid source/track/frame state needed for restoration, not stale UI roots.

## Implementation and compatibility requirements

Prefer exact public/named plugin/view signatures when the provider actually
implements them. Resolve private ownership through structural/body contracts
and string anchors, rejecting ambiguity. Useful anchors from this pass include
`request queued : (`, `AOD_TIME_TICK`, `getAODFinalPosition: component=`,
`registerListener: component=` and `setLowFrequencyDrivenMode mode:`. Confirm
their owners, descriptors, callers and return contracts before selecting one.
The alias list is documentation, not a source of hardcoded obfuscated names.

Before backporting a new boundary to 8.0/8.5/9.5, check both provider and host
contracts. Missing fullscreen/driver support must leave ordinary AOD working.
R8-merged classes, fold screen identity, 9.5 provider indirection and replaceable
blur hosts remain separate compatibility concerns. This pass did not rerun or
expand the offline APK corpus; prior compatibility checks cannot certify these
newly inspected private contracts.

For a future change, validate awake-to-AOD, AOD-to-awake, hidden-AOD return,
wallpaper-disabled AOD, minute rollover and media return, plus per-screen fold
handoffs where available. This investigation changes documentation and JADX
analysis names only, so no production build/device reload was needed.

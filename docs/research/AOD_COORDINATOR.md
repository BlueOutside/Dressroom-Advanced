# Shared AOD coordinator, 2026-12-03

## Ownership

`ambient/AodState.java` stores immutable snapshots per physical display and
logical main/cover wallpaper policy. Physical display, global interactivity,
main-display wakefulness/panel mode, plugin dream lifetime, plugin dozing,
linear/eased fractions and wallpaper/AOD settings remain separate observations.
Missing inputs are unknown, preserving each consumer's previous fallback.
Dream lifetime is not interpreted as Samsung's internal RUN state.

`AodCoordinator` owns one process-local application-context backend: a display
listener, a SCREEN_ON/OFF receiver and one settings observer registered for the
main wallpaper, cover wallpaper and aod_mode keys. Settings reads happen at
initialization and on settings notifications, not in steady-state media draws.
Observers intentionally live for the process so temporarily detached consumers
do not leave stale power/settings snapshots. Subscriptions are explicitly closed;
the backend retains no media view, bitmap or Activity.

Native inputs update state immediately. Subscriber work is coalesced and posted
after native dispatch; screen broadcasts never capture video or touch surfaces.
Fraction-only updates notify only subscribers that request them. Current media
and graphical-depth subscribers do not request fractions, avoiding playback
restarts or depth polling at every morph frame. Closing a subscription from
another thread immediately excludes it from already-posted delivery.

## Named plugin ABI

`AodCoordinatorHooks` uses only exact named plugin signatures:

- boolean onDreamingStarted(ViewGroup, PluginAODSystemUIConfiguration)
- void onDreamingStopped()
- void onDestroy()
- void setIsDozing(boolean, boolean)
- void onDozeAmountChanged(float, float)

All declarations are resolved before installation. This optional hook group has
its own rollback transaction and is installed after the provider's core commit.
An absent/different plugin leaves the shared platform observations available.
No obfuscated class/member name, private enum ordinal or empty
setDozeScreenState callback is used.

The start callback's boolean reports whether AOD presentation started, which can
be false after Samsung has bound a dream waiting for tap-to-show. An optional
DEX contract follows that callback's actual native call and the session flag read
before its verified already-started guard. A false-to-true flag transition records
the bound root even when presentation returns false; an already-started false
result leaves the current root intact. Unknown contracts keep the return-based
fallback. None of these observations imply that AOD pixels are visible.

Sessions have monotonic ownership tokens and weak root references. Root display
transfers retire old ownership and acquire a new token. Stop/destroy captures
the entry session so reentrant replacement or transfer cannot retire a newer
session. Old fractions and stop events are ignored, including after stop.
Replacement clears plugin flags/fractions to unknown without replacing the
independent physical display or panel observations.

The extended offline matrix checks the optional named plugin ABI alongside the
existing provider contracts. Available 8.0, 8.5 and 9.0 AOD inputs have this ABI;
their Clock Style inputs have no AOD plugin and use the platform fallback. The
optional 9.5 fixtures were unavailable for this run. These checks do not prove
live rendering parity across devices or firmware versions.

## Consumers

- LiveCoverController shares the backend instead of installing its own power
  receiver/display listener. MediaCoverWakefulness publishes existing SystemUI
  wake/panel events instead of separately notifying each cover. Cached artwork,
  track identity, native per-cover dozing and reveal logic retain their ownership.
- WallpaperAod and WallpaperMotion share settings observations. WallpaperMotion
  retains its wallpaper-change receiver and reannounces the motion channel to
  attached roots when interactivity changes.
- GraphicalDepthClient uses the per-view physical display snapshot and observes
  visibility changes through a closeable subscription, ending it when targets
  and scans are gone. Its full-cadence transition and 250 ms settled-AOD policy
  are unchanged. Position callbacks and further idle-work reduction are separate
  follow-ups.

The coordinator writes no system setting, driver node, wallpaper or profile.
Wallpaper permission and actual physical AOD visibility remain separate checks.

## Tests and limits

AodStateTest has 191 checks covering unknown/default behavior, immutable/cached
snapshots, independent physical/plugin/fraction inputs, main/cover and multi-display
isolation, OFF-to-DOZE return without SCREEN_ON, interrupted wake, stale/replaced/
stopped sessions and display removal/reuse.

AodCoordinatorProbe runs in the isolated normal test Activity. It checks real
platform initialization, one shared receiver, display identity, cached reads
without repeated resolver calls, coalesced fractional/stable delivery, cross-thread
cancellation and retired-session rejection. It changes only its own process-local
observations, never device settings or the actual AOD session. Its asynchronous
harness waits for posted work before recording completion and removes the test APK.

The full Android and JVM suites and the offline APK matrix are separate from
interactive visual validation. A reload/startup check cannot establish smooth
media/AOD rendering by itself.

Final results: all 42 JVM suites and 40 Android suites passed. The coordinator
Activity passed again after adding cross-thread cancellation (1012 checks,
including 1000 cached reads). The offline matrix passed 18 available APKs with
two optional 9.5 fixtures skipped. Layout, source hygiene, reflection inventory
generation and shim architecture checks passed.

Signed 3.0.1-aod-coordinator-preview1 (30001035) was installed and only SystemUI
was explicitly reloaded. Preview versions skip the automatic updater relaunch.
The focused module log confirmed provider/coordinator hook installation. A
screen-off/on smoke check entered doze and retained the SystemUI process; the
live-wallpaper process was unchanged through install, reload and that cycle.
No wallpaper/profile was applied. Smooth artwork/depth/blur rendering still
needs the user's visual check.

The user subsequently reported that everything seemed okay so far. The next
[native position-update step](AOD_POSITION_UPDATES.md) uses these session roots
and tokens to target depth/glass refreshes without adding another movement timer.

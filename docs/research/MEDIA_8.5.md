# One UI 8.5 media player

## Lyrics page integration (2026-11-23)

JADX MCP inspection of AOD 8.9.32.95 confirms a scaled music holder containing
a ViewPager2 with several native media holders. `getNowBarMusicHeight` and
`getNowBarMusicWidth` use different device/orientation ratios; the page also
animates its holder scale. The media adapter constructs holders ahead of display
and separately binds their visibility, artwork, title and artist. Consequently,
the latest constructed holder is not necessarily the player the user is viewing.

The previous global lyrics controller was retargeted by every holder constructor.
Lyrics could inherit a hidden/offscreen page's controls, title or artwork. Its
fallback container could also be inside the scaled/clipped native pager. These
are concrete black/empty-page failure paths; the individual user reports still
need a visual retest to establish which path affected each device.

The lyrics binding now keeps one controller per controls host, with weak registry
entries and a single active page. Closed/preloaded pages do not register media
listeners or request lyrics. View moves remain deferred until attachment ends.
The active overlay belongs to its actual window; leaving/recycling the player
closes and removes that overlay, including native alpha-only closes.

Bounds map the measured controls through their full ancestor transform into the
overlay window. The safe region excludes system bars/cutouts. Portrait normally
uses the area above the controls; side regions or available lower space
cover landscape/compact layouts. Unmeasured/offscreen/full-window controls cannot
open a zero-sized lyrics page. No guessed 1750px position is used. Layout changes
do not reorder window children; while open, geometry follows native motion.

The 8.x binding uses its own blurred artwork and restores original native title,
artist and artwork alpha/translation on close. It does not depend on the transient
native full-cover layer being visible. Hiding lockscreen clocks/indications now
protects ancestors of the lyrics and player controls. Native control/output touch
listeners are preserved. The lyrics toggle positions beside the measured legacy
output button instead of assuming the One UI 9 icon layout.

Resource checks covered both `now_bar_music_page_holder` and the dashboard's
`facewidget_music_page_holder` in these local samples:

| Provider | Controls resource |
| --- | --- |
| 8.0 AOD 8.9.15.50, Clock Style 8.9.15.39 | `facewidget_music_container_small_expand` |
| 8.5 AOD 8.9.32.95, both 8.9.36.23 samples, Clock Style 8.9.35.60 | `facewidget_music_container_expand_Player` |

All sampled layouts expose separate title, artist and media-output views. The
existing constructor/body signatures are unchanged; no obfuscated runtime lookup
was introduced.

JADX aliases applied to the reference 8.5 AOD project:

| Original | Alias |
| --- | --- |
| `aod.YR` | `LegacyMusicPageViewHolder` |
| `aod.NR` | `LegacyMusicPageAdapter` |
| holder `M(boolean)` | `animateMusicPageVisibility` |
| holder `N()` | `applyMusicPageVisibility` |
| holder `F()` | `isLandscape` |
| holder `g0` | `expandedControls` |
| holder `U` | `albumArtContainer` |
| holder `T` | `albumArtAndTitles` |
| holder `P` | `artworkTransitionContainer` |

Validation: signed preview `2.0.6-legacy-lyrics-preview` (`20006019`) built;
all 29 JVM suites passed, including 645 lyrics checks. Repository/layout/diff
checks passed. The lyrics suite includes portrait, landscape, cutout-safe,
clipped/offscreen and insufficient-space geometry cases. The preview was installed
on the connected One UI 9 phone and SystemUI was reloaded for a shared-code smoke
test. Device validation must cover framed and
fullscreen players, switching pager cards, opening/closing lyrics and rotation
on 8.0 and 8.5. APK inspection does not establish their visual behavior.

Inspected Clock Style 8.9.35.60 through JADX MCP. AOD 8.9.32.95 is compared
against the earlier source inspection and read-only APK binding checks.

## Native layout

`NowBarMediaCardView` owns `album_art_container` and `album_art`, with separate
portrait `media_card_title_actions_container` and landscape
`media_card_title_actions_container_land` layouts. Its `c0(boolean)` configures
the native card and applies tablet/fold/phone dimensions. The player controls
remain in the expanded pill/card layout. This is not 9.0's artwork overlay
reparent/return contract, so its thumbnail motion and controls blur band should
not be transplanted as a shared implementation.

The tablet user confirms that its compact thumbnail does not fly into the
expanded artwork. Keep that native behavior while fixing the clock lifecycle.
Fullscreen artwork uses the dedicated 8.5 fade backend described below.

## Clock depth bug

The clock page's media observer calls `AbsClockView.setMediaExpanded(boolean)`.
Both inspected 8.5 renderers store that flag at `W0`. The module previously
suspended depth through the 9.0 artwork host only, so the 8.5 player could keep
clipping its clock against the wallpaper subject. The user observes this in
portrait; the exact reason it is not visible in their landscape profile is not
yet established. The fix follows media state in both orientations rather than
changing saved portrait/landscape masks.

Clock Style uses observer `aod.WJ`, page state `J0`, return animator `K0` and
view-state enum `aod.cL`. AOD uses observer `aod.ZQ`, page state `K0`, return
animator `L0` and enum `aod.iS`. Each clock page starts a native 300ms animator
after updating the clock flag. These are different from 9.0's spring state.

## Fix

The 8.5 adapter suppresses wallpaper depth when native media expansion is set.
On close it checks the page's actual return animator on the next animation
frame, then waits for completion and a final layout frame before resuming depth.
It does not set clock heights, cancel Samsung's animator or introduce a timer.
Reopening invalidates the old return ticket and removes its listener. Missing
or failed animator lookup releases the suspension instead of leaving depth off.

Saved depth settings and orientation policies are unchanged. 9.0's artwork,
clock return, controls blur and thumbnail layers are unchanged.

## Wallpaper transition

`MediaExpandStateObserver.onChanged` owns a separate wallpaper blur/dim animator.
Clock Style stores it in `C`, with expanded state `E` and status-view host `u`.
AOD stores the equivalent in `D`, with state `F` and host `v`. Both sources use
integer opacity 0-255: opening is 300ms (or immediate for the native nonzero
transition condition), while closing is 200ms. This is not the clock's 300ms
return animator.

The framed artwork can disappear before that wallpaper transition ends. The
fullscreen backend therefore follows the wallpaper animator and retains the last
native texture during close. Native observer callbacks only update opacity and
invalidate the window; source selection/restoration waits until pre-draw, after
Samsung finishes replacing its views and animator. Reopening replaces the old
listener, and disabling the setting releases the retained texture immediately.
The actual wallpaper/provider settings are not changed.

AOD can retire the native artwork view after opening. Once a cover has been
shown, keep that texture while Samsung reports the player expanded, and pick
up a new bitmap if the native artwork becomes available again. Samsung can
also publish the expanded state without starting a wallpaper animator. Use
the settled opacity for that state.

The expanded controls have a tinted image and a separate SemBlurInfo surface
that Samsung uses during the transition. Fullscreen artwork uses an untinted
window blur behind the controls for the whole expanded session. The framed
player uses the same banner when Now Bar glass is enabled. Leave the native
banner visible if the system cannot supply a window blur drawable.

The on-device comparison showed the cover drawn at full opacity in the
settled player. With Clock blur enabled, Samsung then submitted a clock blur
region with full-screen bounds and animated its opacity to 1. With Clock blur
off, the cover stayed visible. Hold the lockscreen clock blur submission while
the fullscreen cover is visible. Replay the latest request once the cover
has faded out, and keep the controls banner on its separate blur surface.

## Wallpaper blur over fullscreen artwork

In AOD 8.9.32.95, MediaExpandStateObserver applies the wallpaper blur to the
SecKeyguardStatusView host. The native opening callback also resubmits it during
the fade. Because the fullscreen artwork is behind that host, window blur can
blur the replacement artwork as well as the wallpaper. The controls use their
own container and are not this surface.

The artwork binding worker uses the media drawable, cropping/scaling it as
needed, without applying a blur there. This distinguishes the inspected path
from an already blurred source bitmap; it does not establish the affected
user's exact provider build or backend.

MediaWallpaperBlur records native SemBlurInfo requests only for the legacy
status-host class. Once the fullscreen layer actually presents artwork, it
suppresses that host's blur. Closing, disabling or detaching releases the hold
using the latest native request, including a native clear. A restored blur
drawable receives the current native fade alpha. Clock, widget and controls
surfaces are not matched by this override.

This integration runs only from the 8.5 artwork backend and uses stable framework
and status-view contracts. The captured-blur callback through SystemUI is a
separate backend; this patch does not intercept that callback. The affected
user's settled fullscreen result still needs confirmation. State checks cover
native updates while held, release, native clears and independent hosts; the
existing media-return/fade probe checks the 8.5 layer lifecycle.

## 8.0 bottom shortcut overlap (2026-11-29)

Reported on One UI 8.0: the expanded player shows two dark circles at its
lower corners. Those are the lock screen shortcut buttons. Their tint comes
from `color/shortcut_bg_color_black_tint` and `shortcut_black_tint` in the 8.0
SystemUI resources, so a black circle with a black icon is a shortcut whose
tint no longer matches what is behind it, not a drawing artifact.

The artwork backdrop clears the background of `keyguard_status_view` and the
expand content roots, because those normally cover the wallpaper. On 8.0 that
same background is what hides the bottom shortcuts. The backdrop only faded
`left_shortcut_area` and `right_shortcut_area` during the collapse animation,
so while the player stayed expanded the untouched buttons remained above the
artwork.

The backdrop now tracks `keyguard_bottom_shortcut_area` and
`lockscreen_shortcut_blur_panel` as well, and fades a tracked view only while
the painted artwork rectangle overlaps it by more than a four pixel margin.
Layouts that keep the buttons below the card are unchanged, which is the 9.x
behaviour. Restoring goes through the existing reveal hold, so a collapse,
disable or detach returns the native alpha.

`MediaContractsTest` covers the overlap rule: covered buttons on both sides,
artwork ending above the row, artwork beside a button, a one pixel graze,
collapsed bounds, unmeasured bounds and invalid artwork geometry. The connected
test phone runs One UI 9, where the buttons sit below the card and this rule
leaves them alone.

## Spotify Canvas without the dead service (2026-11-29)

The Canvas provider was disabled because its lookup service,
`spotify-canva.vercel.app/api/canvas`, now answers `HTTP 402` with
`DEPLOYMENT_DISABLED`. Every lookup failed there regardless of authentication,
which is why the option silently produced no Canvas.

The replacement is Spotify's own Pathfinder query. The relevant discovery is
that Canvas metadata is account scoped: an anonymous TOTP token answers
`canvas: null` for every track, no matter how many exist, so no token
improvement alone could fix the lookup. A user session is required.

Verified against the live service:

| Step | Request | Result |
| --- | --- | --- |
| TOTP secret | `GET secrets/secretDict.json` | highest version wins |
| anonymous token | `GET open.spotify.com/api/token?reason=init&productType=mobile-web-player&totp=..` | `200`, `isAnonymous=true` |
| session token | same URL with `productType=web-player` plus `Cookie: sp_dc=..` | `200`, `isAnonymous=false` |
| canvas metadata | `POST api-partner.spotify.com/pathfinder/v2/query` | `data.trackUnion.canvas` |
| canvas media | the returned `canvaz.scdn.co` URL | `206`, `video/mp4`, no auth |

The canvas operation uses `operationName: "canvas"`, persisted hash
`575138ab27cd5c1b3e54da54d0a7cc8d85485402de26340c2145f0f6bb5e7a9f`, variables
`{"trackUri":"spotify:track:<id>"}` and the `app-platform: WebPlayer` header.
The answer is either `{fileId, type, uri, url}` or `null`. `type` is
`VIDEO_LOOPING_RANDOM` for the tracks tested; a `url` that is not a video is
treated as no Canvas. `null` is a real answer and is cached as such.

Dead ends worth recording: `get_access_token` is blocked by the Spotify WAF
(`403 URL Blocked`), `/api/token` without a TOTP challenge answers `400`, and
`spclient.wg.spotify.com/canvaz-cache/v0/canvases` returns an empty list for
every track and payload shape. The web player `getTrack` hash does not carry
Canvas fields.

The cookie is a full account session, so it is never bundled: the user pastes
`sp_dc` in the module settings, `SettingsProvider` stores it AES-GCM encrypted
with a non-exportable Android Keystore key in app-private preferences, and
SystemUI reads it back through the provider. A cookie that cannot be decrypted
after a reinstall is reported as missing rather than as "no Canvas". Anonymous
searches keep working without it.

`LiveCoverContractsTest` covers the request body, the response parser including
`canvas: null` and image URLs, the cookie sanitizer (pair, header line, quotes,
control characters, alphabet, length) and the session token parser, while
`SpotifyCanvasAnimatedCoverProvider` now reports an unanswered lookup instead of
an empty one when no cookie is stored, so no false negative is cached. The
settings panel exposes the artwork source selector again with the cookie entry.

## 8.0 shortcut cutout (2026-11-29, follow-up)

A reporter on the first fix confirmed the buttons do disappear, but a circular
patch of sharp wallpaper stays exactly where each button was, inside the card.
That rules out a tint or icon problem: sharp wallpaper means a window through
the card layer, and the circle shape comes from the button footprint, not from
anything still being drawn. The cut also appears only with the full screen
player, never with the compact card, which fits a glass disc that samples the
wallpaper: invisible while the card is the only thing on screen, obvious once
artwork fills the display.

The owner is a view-scoped blur or cutout region. Those regions follow the view
that owns them, so `setAlpha(0)` hides the button artwork while the region keeps
compositing the wallpaper underneath. The hold therefore also sets the tracked
views `INVISIBLE`, swaps their background for a no-op drawable and restores both
when coverage ends, on collapse reveal, and in `restore()`.

The 8.0 reporter confirmed the result on 2026-11-29. Their build runs the cut
through `OneUi85FullscreenArt` rather than the 9.x backdrop, so the hold had to
be added there as well; see the next section.

## Lock icon over the lyrics page (2026-11-29)

The padlock is not part of the media subtree, which is why the lyrics page left
it showing. `res/layout/status_bar_expanded.xml` places
`com.android.keyguard.SecLockIconView` (id `sec_lock_icon`, weight in the top
centre) directly under `NotificationPanelView`, with the themed
`SystemUIImageView` id `lock_icon` inside it. The existing element walk starts
at the media control host, so it never reaches that sibling.

`SecLockIconViewController` drives the view through `setVisibility(0/4)` and
resets the icon alpha to one on biometric and bouncer callbacks, so an alpha
only fade would be undone. The lyrics page now looks the padlock up from the
window root by id (`sec_lock_icon`, `lock_icon`, `unlock_icon_view`) with a
class-name fallback, holds it invisible and transparent on every lyrics frame,
and restores the saved visibility and alpha when the page closes.

`LyricsContractsTest` covers the id and class matcher, including the neighbours
that must not be treated as the padlock (`lock_clock_blur`,
`lockscreen_shortcut_blur_panel`, `keyguard_indication_area`,
`facewidget_clock_container`, `keyguard_header`). The One UI 8.x variant of the
same view is called `sec_lock_icon_view`; the matcher accepts both spellings.

## The 8.x player is a different class (2026-11-29)

A tester's log settled where the cut lives. Their build draws the full screen
player through `OneUi85FullscreenArt` (`DR85Cover` trace lines), not through
`MediaFullscreenExtras`, so every shortcut change made in the 9.x backdrop
never ran on an 8.x device. That also explains why the 9.x hold really is a
no-op there: the ids it tracks are not the ones that window uses.

`OneUi85FullscreenArt.Layer` now holds the shortcut glass while the cover is
presented: it collects every view in the window whose id contains `shortcut`,
blanks its background through the existing `Blank` drawable, holds its alpha at
zero through `MediaBlurHost`, and releases both in `restore()`. Matching the id
substring rather than a fixed id list is what makes the hold work on 8.x, whose
views are not the 9.x ones. The 8.0 reporter confirmed the cut is gone with the
preview build that carried this change.

The same log also shows `Native artwork shader unavailable` on that device,
which is the documented fallback to the timed blend and is unrelated to this
cut.

## Lyrics page: distance blur, line end and tiny asides (2026-11-29)

Three changes on the lyrics page, all backed by pure helpers in
`LyricsTiming` so they run under JVM contracts rather than only on a device.

Distance blur: rows away from the current line were capped at 4dp
(`min(4, (distance - 0.25) * 0.9)`). The curve now lives in
`LyricsTiming.distanceBlurDp` with a 7dp ceiling and a 1.3 slope, so nearby
lines stay readable and further verses recede. Focus and manual browsing still
flatten it, and the render effect bucket count follows the new ceiling (28
quarter dp steps instead of 16).

Line end: a finished line used to freeze its last fill (`lastSungProgress`), so
a trailing word could stay part sung and keep creeping after the vocal ended,
and word spans that stop before trailing punctuation never reached a full line.
`LyricsTiming.rowProgress` now returns 1 exactly at the line end, which
completes the last word and lets the row leave the current state immediately.
`lastSungProgress` had no readers left and is gone.

Tiny asides: sources write a second voice inline as `I hear you (hear you too)`
while still counting one lyric. `LrcParser.backgroundSpans` reports those
bracket ranges (nested and unclosed included) and `LyricsView` applies a
`RelativeSizeSpan` at `LyricsTiming.BACKGROUND_ASIDE_SCALE` (0.72), so the aside
renders smaller inside the same row without disturbing the karaoke sweep or the
wrap. Separate backing-vocal lines already rendered at 0.74 and keep doing so,
and concurrent lines remain concurrently highlighted through
`findActiveLineIndices`.

One deliberate limit: plain LRC gives line starts only, so the parser still does
not invent overlaps between consecutive lines. Two lines highlight together when
the source marks it, through identical timestamps, explicit end times, or an
aside inside the line.

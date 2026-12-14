# How OPENKaraoke puts the stage on a TV

This document explains the two TV output paths, why the app needs both, and how to
diagnose a setup that keeps showing the wrong thing.

---

## 1. What the app does today (step by step)

1. `MainActivity.startHostMode()` starts the host server and then calls
   `setupExternalDisplays()`.
2. `setupExternalDisplays()` registers a `DisplayManager.DisplayListener` and calls
   `refreshPresentation()` immediately.
3. `refreshPresentation()`
   * dumps every display from `DisplayManager.getDisplays()` (id, name, flags, size)
     into logcat under the `OpenKaraoke` tag and into the host UI,
   * prefers `getDisplays(DISPLAY_CATEGORY_PRESENTATION)`,
   * falls back to any non-default, non-private display,
   * picks one target and calls `showTvPresentation(target)` when the display id
     changed.
4. `showTvPresentation()` creates a `TvPresentation` (a `Dialog` bound to that
   display) and calls `show()` inside a `try/catch` for
   `WindowManager.InvalidDisplayException`. On failure it logs, clears the
   presentation and falls back to the mirrored stage.
5. `TvPresentation.onCreate()` installs all three ViewTree owners (lifecycle,
   saved-state, view model), adds a `ComposeView` rendering `TvScreen`, and sets the
   window to opaque black + keep-screen-on.
6. `TvScreen` draws the stage: header, the 16:9-ish video Surface holding
   `YouTubePlayerView` (a WebView running the YouTube IFrame API) and the
   now-playing overlay, plus the Up Next / QR panel.
7. `TvOutputMode` decides which of the two UI layouts the host phone shows:
   * `PRESENTATION` — `HostPhoneScreen`, the normal remote-control console,
   * `MIRRORED_STAGE` — `LocalStageScreen`, the stage drawn fullscreen on the phone.

## 2. Why "black screen, portrait proportions" happened

The Presentation API can only draw on a **logical display that Android exposes to
your app**. Cheap wired mirroring dongles (and vendor apps such as *Mirroring
Tool*, 深圳市先智物联科技有限公司) usually do **not** create one: the dongle grabs
the phone framebuffer through MediaProjection and the phone still has exactly one
display. Consequences:

* `getDisplays(DISPLAY_CATEGORY_PRESENTATION)` returns nothing,
* the old code then set `hasExternalTv = false` and never drew anything,
* the host UI (`HostPhoneScreen`) is a dark, portrait console, so the TV showed a
  dark, portrait, slightly grey rectangle — a plain screen mirror of the phone,
* the moment the app was closed the vendor app resumed its normal mirroring.

The "slightly bordered rectangle" seen after adding a song is `TvScreen`'s video
`Surface` (black with a 1dp outline) inside the in-app preview — proof that the
stage composable renders fine, but was never reaching the TV.

Two smaller bugs were fixed at the same time:

* the presentation window had no opaque background (greyish window), and
  `requestWindowFeature` ran after `super.onCreate()`,
* `TvPresentation.onStop()` disposed the composition, so backgrounding the activity
  left a frozen/blank image on the TV,
* the WebView had no `MATCH_PARENT` layout params and no explicit hardware layer,
  which is a known cause of black YouTube video on secondary displays.

## 3. The two modes

| Mode | When | What the phone shows | What the TV shows |
| --- | --- | --- | --- |
| `PRESENTATION` | Android exposes a secondary/presentation display (HDMI out, DeX, Cast receiver, some USB-C adapters) | `HostPhoneScreen` console, portrait | `TvScreen` drawn by the Presentation |
| `MIRRORED_STAGE` | No usable display — the common wired-dongle case | `LocalStageScreen`, fullscreen landscape stage + auto-hiding control strip; console opens as an overlay | whatever the dongle mirrors, i.e. the stage |

In `MIRRORED_STAGE` the activity is locked to `SENSOR_LANDSCAPE` and put in
immersive mode so the status/navigation bars are not mirrored onto the TV. The
stage composable stays mounted the whole session, so opening the host console never
reloads the YouTube player or restarts the song.

`HostPhoneScreen` shows the current mode, a **Use TV / Use phone** toggle
(`forceMirroredStage`) and the raw display dump, so a device that exposes a display
the dongle then ignores can still be driven from the phone-rendered stage.

## 4. Diagnosing your setup

1. Start a host room, open the host console. The top card shows something like
   `all=1 presentation=0` followed by one line per display.
   * `all=1` (only display #0) → the dongle exposes no display; the mirrored stage
     is the only possible path. Run the app in landscape, keep the screen on, and
     let *Mirroring Tool* mirror it.
   * `all=2` with `PRESENTATION` on the second one → the Presentation path should
     work; if the TV still mirrors, tap **Use phone**.
   * `all=2` **without** `PRESENTATION` → likely a virtual/private display created
     by the vendor app; the app skips private displays and uses the mirrored stage.
2. Full logcat detail: `adb logcat -s OpenKaraoke`.
3. If the stage appears but video is black while audio plays, the WebView/GPU path
   on that display is the culprit — check that `hardwareAccelerated` is still on in
   the manifest and that the dongle is not forcing a software compositor.

## 5. Things a dongle cannot do (set expectations)

* A pure mirroring dongle cannot show a picture that is not on the phone screen.
  The phone must display the stage; there is no way around it without a driver-level
  external display.
* Apps that render video with a protected surface (DRM/HDCP) appear black when
  mirrored. The YouTube IFrame WebView does not use a protected surface, but
  hardware overlays on some GPUs do; if a specific phone shows black video only when
  mirrored, disabling hardware overlays in Developer options is a quick test.
* Screen-off mirroring requires the vendor app's own "screen off" feature; the app
  keeps the screen on with `FLAG_KEEP_SCREEN_ON`.

## 6. On-stage UI: fullscreen video, corner QR, floating controls

The stage is designed so the song is the screen.

| Element | When it is on screen | Where |
| --- | --- | --- |
| Video | whenever a song is playing | full bleed, no chrome, no letterbox |
| Join QR | whenever the host leaves it on | small rounded badge, bottom-right |
| Now-playing / up-next strip | lobby, playback failure, or host enables it | lower third, faded |
| Controls | only after a tap, then 4 s idle | small floating pop, bottom-left |

* **The QR toggle now really hides the QR.** It used to be overridden by an
  "always show while there are no guests" rule in three places, which made the
  button look broken in an empty room. Hiding it hides the badge on the TV, the
  invite card in the console, and the preview.
* **The now-playing strip has its own switch** ("Now-playing bar on TV") so you
  can hide the bar and keep the QR, or the reverse. They are separate fields in
  `RoomState` (`qrVisible`, `showStatus`).
* **Controls are not part of the picture.** They are drawn by the host phone
  layer, not the stage, so they never get baked into what the TV shows for more
  than a few seconds.

## 7. When the TV stretches the picture ("Stretch fix for this TV")

Most dongles and most TVs take whatever the phone sends and force it to 16:9. On
a 2340x1080 (19.5:9) phone that makes everything about 22% too wide.

Turn on **Stretch fix for this TV** in the host console (it is remembered per
device) and the mirrored stage stops trying to look correct on the phone:

* the stage is laid out at `screenHeight * 16 / 9` px wide and at the screen's
  full height, then drawn across the phone's real width;
* the phone therefore shows a horizontally squashed picture — expected;
* the dongle/TV stretches it back, landing on correct 16:9 geometry at the
  panel's real resolution, with no black bars anywhere.

The math lives in `mirrorStageWidthPx()` (`ui/tv/StageGeometry.kt`) and is
unit-tested against a 2340x1080 panel. Leave the switch off if your TV shows the
picture with black side bars (it is respecting the aspect ratio) — in that case
the normal 16:9 stage is already correct.

# Mi-FreeForm

Floating-window (freeform) support for **LineageOS 24 (Android 17)**, implemented as a
**libxposed API 102** module.

This is a modern rewrite of [YAMF](https://github.com/duzhaokun123/YAMF) /
[Mi-FreeForm](https://github.com/sunshine0523/Mi-FreeForm). The idea is unchanged: every
floating window is a `VirtualDisplay` rendered into an overlay `Surface`, and the task of the
app you want to float is moved onto that display. Because the app really is displayed on a
secondary display, `FLAG_SECURE` windows, multiple instances and system-level overlays all keep
working.

## Features

* **Entry point in Recents** – open Recents, tap the ⋮ menu on any app card and choose
  “Open in window” (“以小窗打开” / “以子母畫面開啟”). Nothing else in the launcher is hooked.
* Up to 8 independent floating windows at the same time.
* The virtual display uses a longer edge of 80% of the real screen and keeps the shorter edge
  unchanged, so apps lay themselves out in a sane size; the window scales that picture and
  resizing is instant (it never waits for the app to relayout).
* A narrow strip on top of the window moves it; tapping the centred “…” opens a small popup
  menu with the rotate action.
* A narrow gesture bar at the bottom: drag its left/right ends to resize, or drag the centred
  capsule. Dragging up past the threshold closes the window, dragging down past it promotes the
  app to a normal fullscreen window; releasing before the threshold slides the window back with
  an animation. Crossing the threshold twice (going and coming back) gives haptic feedback both
  times.
* Tap any window to bring it to the front.
* Rotate from the popup menu: the virtual display becomes landscape (or portrait again) and the
  app is told so. Apps that lock themselves to portrait are left untouched; landscape-locked
  apps open in landscape; orientation changes requested by the app are followed.
* Windows close themselves when their app finishes.
* Window contents are user scoped.
* UI strings in English, Simplified Chinese and Traditional Chinese.
* Launcher UI to list installed apps, send the current top task to a window, close all windows
  and edit the module configuration.

## Requirements

* LineageOS 24 (Android 17) device (`system_server` hooks plus `Launcher3` hooks).
* A libxposed **API 102** framework (e.g. LSPosed) and root.
* Android SDK platform 37 and JDK 17 to build.

## Building

```bash
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`.

The libxposed API 102 jar is vendored in `app/libs/` and used as `compileOnly`: the framework
provides the API at runtime, so it must not be packaged into the APK.

## How it works

| Component | Hook / entry | Purpose |
| --- | --- | --- |
| `FreeFormModule` | `META-INF/xposed/java_init.list` | libxposed entry point for `system_server` and the Launcher3 process |
| `HookSystem` | `ActivityManagerService.systemReady`, `*checkBroadcastFromSystem`, `InputManagerService#injectInputEvent` | resolve hidden services after boot; let the module's broadcast actions through the system-broadcast whitelist; aim the hardware back key at the focused floating window |
| `HookSystemUi` | `BackAnimationController#startBackNavigation` | intercept the predictive-back gesture before it reaches ActivityTaskManager and inject a back key into the floating window's display instead |
| `HookLauncher` | `TaskOverlayFactory#getEnabledShortcuts` | append an “Open in floating window” `RemoteActionShortcut` to the Recents task menu |
| `WindowController` | broadcast receiver in `system_server` | owns the windows, handles requests from the launcher and from the module UI |
| `TaskMonitor` | `IActivityTaskManager#registerTaskStackListener` | turns platform task callbacks into cheap refresh events instead of a tight polling loop |
| `AppWindow` | `VirtualDisplay` + overlay view | creates the display, moves/starts the task, owns dragging, resizing, the capsule gestures and rotation |

The module UI and `system_server` talk over explicit broadcasts (`io.github.axonex.mifreeform.action.*`);
no AIDL, no content provider and no `ServiceManager`-provided binder is needed. Hidden platform
APIs (`IActivityTaskManager`, `IWindowManager`, `IInputManager`, `UserHandle`, …) are reached
through reflection so the module keeps working when a signature moves between platform versions.

`system_server` publishes the display that currently owns the system back action to SystemUI in a
`Settings.Global` entry (the framework's remote preferences are read-only inside hooked processes,
and SystemUI cannot read files under `/data/system`). The gesture belongs to the last touched
window for eight seconds, or for as long as its task keeps the input focus. On startup the
module also clears the `enable_freeform_support` setting that an earlier build left behind.

`META-INF/xposed/module.prop` declares `minApiVersion=102` / `targetApiVersion=102`, and
`META-INF/xposed/scope.list` scopes the module to `system`, `android`, `com.android.launcher3`,
`com.google.android.apps.nexuslauncher` and `com.android.systemui`.

## Configuration

The overlay app (`MainActivity` → *Settings*) edits the values stored in
`/data/system/mifreeform.json`:

| Key | Default | Meaning |
| --- | --- | --- |
| `densityDpi` | 0 | density of the virtual display; 0 follows the real display |
| `flags` | 1028 | `VIRTUAL_DISPLAY_FLAG_*` mask (`SECURE | TRUSTED`) |
| `windowfy` | 0 | 0 = move the existing task, 1 = start a new instance, 2 = automatic |
| `surfaceView` | false | render into a `SurfaceView` instead of a `TextureView` |
| `recentsBackHome` | false | press HOME after opening a window from Recents |
| `showImeInWindow` | true | move the IME to the focused window's display only, so two windows never compete for the keyboard |
| `windowScalePercent` | 55 | initial window width as a percentage of the screen; the height follows the display aspect ratio |

## Limitations

* The Recents entry only exists on launchers that build their task menu through
  `TaskOverlayFactory` (LineageOS 24 / Android 17 Launcher3 does).
* Dragging the capsule down past the threshold moves the task back to the default display and
  closes the window, so the app ends up as a regular fullscreen app.
* Dragging the capsule up past the threshold closes the window; the task lives on the virtual
  display, so the app is stopped with it.
* Rotation changes the virtual display shape (`VirtualDisplay#resize`) after pinning the
  display rotation to 0. Whether an app follows the new configuration is up to the app; apps
  that declare a fixed portrait orientation are skipped by the rotate action.
* The window overlay itself is not focusable, so the on-screen navigation bar is drawn by the
  main display. The system back action belongs to the last touched window for eight seconds (or
  while its task keeps the input focus): the 3-button BACK is retargeted in `InputManagerService`
  and the gesture is intercepted in `BackAnimationController`, because predictive back cannot
  build a starting window for a private display.
* The IME is hosted by the focused window's display only; while no window is focused the platform
  default is restored. Closing a window hides the IME before releasing the display.
* The virtual display is pinned to fullscreen (`IWindowManager#setWindowingMode`) so apps never
  fall back to the Android 17 desktop/taskbar shell inside a window.
* Android 17 changes the argument lists of several hidden interfaces; all calls degrade to a
  logged no-op if a symbol cannot be resolved.
* If the system refuses to move a task onto the virtual display, the module falls back to
  launching the activity with `ActivityOptions#setLaunchDisplayId`.
* Only verified by compiling against Android 17 (SDK 37); no physical LineageOS 24 device was
  available while this release was prepared.

## License

GPL-3.0, inherited from YAMF / Mi-FreeForm. See [LICENSE](LICENSE).

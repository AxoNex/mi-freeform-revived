# Mi-FreeForm

Floating-window (freeform) support for **LineageOS 24 (Android 17)**, implemented as a
**libxposed API 102** module.

This is a modern rewrite of [YAMF](https://github.com/duzhaokun123/YAMF) /
[Mi-FreeForm](https://github.com/sunshine0523/Mi-FreeForm). The module no longer creates its own
`VirtualDisplay`: a floating window **is a normal freeform task** on the default display, and
the module only draws two thin overlay strips (a drag handle on top, a gesture bar at the
bottom) around it. Focus, input, the input method, back handling and the task lifecycle are all
owned by the system, which is what keeps IME and SystemUI stable.

## Features

* **Entry point in Recents** – open Recents, tap the ⋮ menu on any app card and choose
  “Open in window” (“以小窗打开” / “以子母畫面開啟”). Nothing else in the launcher is hooked.
* Up to 5 floating tasks at the same time.
* The window is a freeform task whose shape follows the screen: the long edge is 80% of the
  screen's long edge by default and the short edge is the screen's short edge, so apps lay
  themselves out in a sane size.
* A narrow strip above the window moves it; tapping the centred “…” opens a small popup menu
  with the rotate action.
* A narrow gesture bar below the window: drag its left/right ends to resize, or drag the centred
  capsule. Dragging up past the threshold closes the window, dragging down past it promotes the
  app to a normal fullscreen window; releasing before the threshold slides the window back with
  an animation. Crossing the threshold twice (going and coming back) gives haptic feedback both
  times.
* Tap any window (or its app) and the system focuses it – the chrome follows the task, and the
  task that was touched is the one on top.
* Rotate from the popup menu: the task's bounds are swapped to a landscape shape (long edge 80%
  of the screen's long edge), so the app receives a landscape configuration. Apps that lock
  themselves to portrait are skipped.
* Windows disappear when their app finishes.
* UI strings in English, Simplified Chinese and Traditional Chinese.
* Launcher UI to list installed apps, send the current top task to a window, close all windows
  and edit the module configuration.

## Requirements

* LineageOS 24 (Android 17) device with freeform windowing support (`system_server`, `SystemUI`
  and `Launcher3` hooks are installed by the module).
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
| `FreeFormModule` | `META-INF/xposed/java_init.list` | libxposed entry point for `system_server`, `SystemUI` and the Launcher3 process |
| `HookSystem` | `ActivityManagerService.systemReady`, `*checkBroadcastFromSystem` | resolve hidden services after boot; let the module's broadcast actions through the system-broadcast whitelist |
| `HookSystemUi` | `CaptionWindowDecorViewModel#onTaskOpening` / `#shouldShowWindowDecor` (and the desktop-mode decorator) | hide the system title bar so the module can draw its own chrome |
| `HookLauncher` | `TaskOverlayFactory#getEnabledShortcuts` | append an “Open in window” `RemoteActionShortcut` to the Recents task menu |
| `WindowController` | broadcast receiver in `system_server` | owns the tasks, handles requests from the launcher and from the module UI |
| `FreeformWindow` | `ActivityOptions#setLaunchBounds` + `ActivityOptions#setLaunchWindowingMode(FREEFORM)`, then `IActivityTaskManager#resizeTask` | launches the freeform task, keeps its bounds in sync with drags/resizes, attaches the chrome |
| `ChromeViews` | overlay windows (`TYPE_APPLICATION_OVERLAY`, not focusable) | the drag strip, the dots menu and the bottom gesture bar |

The module UI and `system_server` talk over explicit broadcasts (`io.github.axonex.mifreeform.action.*`);
no AIDL, no content provider and no `ServiceManager`-provided binder is needed. Hidden platform
APIs (`IActivityTaskManager`, `UserHandle`, …) are reached through reflection so the module keeps
working when a signature moves between platform versions. SystemUI reads the caption switch
through a system property (`persist.mifreeform.hide_caption`) because it cannot read the module
configuration file.

`META-INF/xposed/module.prop` declares `minApiVersion=102` / `targetApiVersion=102`, and
`META-INF/xposed/scope.list` scopes the module to `system`, `android`, `com.android.launcher3`,
`com.google.android.apps.nexuslauncher` and `com.android.systemui`.

## Configuration

The overlay app (`MainActivity` → *Settings*) edits the values stored in
`/data/system/mifreeform.json`:

| Key | Default | Meaning |
| --- | --- | --- |
| `windowScalePercent` | 55 | initial window width as a percentage of the screen width |
| `aspectPercent` | 80 | long edge of the window as a percentage of the screen's long edge; the short edge stays the screen's short edge |
| `hideSystemCaption` | true | hide the system title bar and let the module draw the drag strip and gesture bar |

## Limitations

* The Recents entry only exists on launchers that build their task menu through
  `TaskOverlayFactory` (LineageOS 24 / Android 17 Launcher3 does).
* Freeform is a system feature: the module flips `enable_freeform_support` and
  `ActivityTaskManagerService`'s capability flag, but the task menu and the window decoration
  classes are version-specific. If the system refuses to create the freeform task the launch is
  logged and no window appears.
* A fullscreen task cannot be turned into a freeform one through the public
  `IActivityTaskManager` API, so “open from Recents” removes the recents card and starts a fresh
  freeform instance of the same app.
* “Rotate” only swaps the task bounds (80% of the long edge in landscape). It is a window-shape
  change, not a pixel-level display rotation: the app is relaid out by the system.
* Dragging the capsule down past the threshold closes the window and the app continues as a
  normal fullscreen task; dragging up closes the window and the task with it.
* The caption hook hides the title bar for every freeform task, not only the module's windows,
  while `hideSystemCaption` is enabled.
* The module is only verified by compiling against Android 17 (SDK 37); no physical LineageOS 24
  device was available while this release was prepared.

## License

GPL-3.0, inherited from YAMF / Mi-FreeForm. See [LICENSE](LICENSE).

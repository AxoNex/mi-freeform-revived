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
* The virtual display always renders at the real screen resolution, so apps lay themselves out
  exactly as they do full-screen; the window scales that picture down and keeps the screen
  aspect ratio. Resizing is instant and never waits for the app to relayout.
* Drag the nine-dot handle on the left of the control bar to move a window; drag the
  bottom-right grip to change its size.
* Tap any window to bring it to the front.
* Control bar: back, home, fullscreen (zoom to the whole screen), toggle IME policy, close.
  The controls live in a horizontal scroller so every button stays reachable in narrow windows.
* Long-press the close button to open the app picker.
* Window contents are user scoped; title/icon follow the top task.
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
| `HookSystem` | `ActivityManagerService.systemReady`, `*checkBroadcastFromSystem` | resolve hidden services after boot; let the module's broadcast actions through the system-broadcast whitelist |
| `HookLauncher` | `TaskOverlayFactory#getEnabledShortcuts` | append an “Open in floating window” `RemoteActionShortcut` to the Recents task menu |
| `WindowController` | broadcast receiver in `system_server` | owns the windows, handles requests from the launcher and from the module UI |
| `AppWindow` | `VirtualDisplay` + overlay view | creates the display, moves/starts the task and renders the surface |

The module UI and `system_server` talk over explicit broadcasts (`io.github.axonex.mifreeform.action.*`);
no AIDL, no content provider and no `ServiceManager`-provided binder is needed. Hidden platform
APIs (`IActivityTaskManager`, `IWindowManager`, `IInputManager`, `UserHandle`, …) are reached
through reflection so the module keeps working when a signature moves between platform versions.

`META-INF/xposed/module.prop` declares `minApiVersion=102` / `targetApiVersion=102`, and
`META-INF/xposed/scope.list` scopes the module to `system`, `android`, `com.android.launcher3`
and `com.google.android.apps.nexuslauncher`.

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
| `showImeInWindow` | true | set the display IME policy to `LOCAL` |
| `windowScalePercent` | 55 | initial window width as a percentage of the screen; the height follows the screen aspect ratio |

## Limitations

* The Recents entry only exists on launchers that build their task menu through
  `TaskOverlayFactory` (LineageOS 24 / Android 17 Launcher3 does).
* “Fullscreen” zooms the floating window to the full screen; the task stays on its virtual
  display. Closing the window (or hitting back from the window controls) moves the task back to
  the default display.
* The window keeps the screen aspect ratio, so there is no in-place rotation button; rotating
  the device rotates the window with it.
* The IME button only has a visible effect while a text field inside the window has focus: it
  switches the display IME policy between `LOCAL` (keyboard inside the window) and
  `FALLBACK_DISPLAY` (keyboard on the main display).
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

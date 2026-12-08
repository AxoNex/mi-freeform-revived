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
* The virtual display uses a longer edge measured as a percentage of the real screen (75% by default) and keeps the shorter edge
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
* Android SDK platform 37 and JDK 21 to build.

## Building

Builds run on GitHub Actions; the workflows are the supported build path and no local build
is required or part of the release process.

| Workflow | Trigger | Output |
| --- | --- | --- |
| `Canary` | every push, pull request, manual run | release-signed, non-published APK artifact (14 days) |
| `Release` | pushing a `v<versionName>` tag | GitHub release with the APK, its `.sha256` and release notes |
| `Init Signing Keys` | manual | validates or generates the release keystore secrets |

`Canary` and `Release` both build with `./gradlew --no-daemon assembleRelease`; both read the
keystore exclusively from repository secrets, so CI never needs a key in the working tree.

The libxposed API 102 jar is vendored in `app/libs/` and used as `compileOnly`: the framework
provides the API at runtime, so it must not be packaged into the APK.

## Versioning

The project version lives in exactly one place:

* `app/build.gradle.kts` -- `versionCode` and `versionName` in `defaultConfig`.

`META-INF/xposed/module.prop` only carries the libxposed API range (`minApiVersion` /
`targetApiVersion`), not the app version. When releasing, bump both values, commit, then push a
tag whose name matches `versionName` (for example `v1.1.0`); the `Release` workflow refuses to
publish when they differ.

## Release signing

All four values are repository secrets, created once by the `Init Signing Keys` workflow
(`.github/workflows/init-keys.yml`, `scripts/init-signing-keys.sh`):

| Secret | Content |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | base64 of the PKCS12 keystore |
| `ANDROID_KEYSTORE_PASSWORD` | keystore password |
| `ANDROID_KEY_ALIAS` | key alias (default `axonex`) |
| `ANDROID_KEY_PASSWORD` | key password |

The preferred path is to generate the keystore locally and enter the four values in
**Settings -> Secrets and variables -> Actions**; the key then never travels through Actions.
The workflow's `generate` mode exists for convenience, but its `secrets_token` input stays in
the run event, so delete the run afterwards. `validate` mode only prints certificate metadata.

`app/build.gradle.kts` reads signing values from `keystore.properties` (git-ignored) first and
from `MIFREEFORM_KEYSTORE` / `MIFREEFORM_KEYSTORE_PASSWORD` / `MIFREEFORM_KEY_ALIAS` /
`MIFREEFORM_KEY_PASSWORD` second. Without either, release builds fall back to the debug key so
a fork still builds, and both CI workflows fail instead of publishing an unsigned build.

## How it works

| Component | Hook / entry | Purpose |
| --- | --- | --- |
| `FreeFormModule` | `META-INF/xposed/java_init.list` | libxposed entry point for `system_server` and the Launcher3 process |
| `HookSystem` | `ActivityManagerService.systemReady`, `*checkBroadcastFromSystem` | resolve hidden services after boot; let the module's broadcast actions through the system-broadcast whitelist |
| `HookLauncher` | `TaskOverlayFactory#getEnabledShortcuts` | append an “Open in floating window” `RemoteActionShortcut` to the Recents task menu |
| `WindowController` | broadcast receiver in `system_server` | owns the windows, handles requests from the launcher and from the module UI |
| `TaskMonitor` | `IActivityTaskManager#registerTaskStackListener` | turns platform task callbacks into cheap refresh events instead of a tight polling loop |
| `AppWindow` | `VirtualDisplay` + overlay view | creates the display, moves/starts the task, owns dragging, resizing, the capsule gestures and rotation |

The module UI and `system_server` talk over explicit broadcasts (`io.github.axonex.mifreeform.action.*`);
no AIDL, no content provider and no `ServiceManager`-provided binder is needed. Hidden platform
APIs (`IActivityTaskManager`, `IWindowManager`, `IInputManager`, `UserHandle`, …) are reached
through reflection so the module keeps working when a signature moves between platform versions.

`system_server` no longer reroutes the system back action: the ⋮ menu inside a floating window
carries its own *Back* button (leftmost) and *Rotate* button, and both act on the window's task
directly. On startup the module also clears the `enable_freeform_support` setting that an earlier
build left behind.

`META-INF/xposed/module.prop` declares `minApiVersion=102` / `targetApiVersion=102`, and
`META-INF/xposed/scope.list` scopes the module to `system`, `android`, `com.android.launcher3` and
`com.google.android.apps.nexuslauncher`.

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
| `windowScalePercent` | 55 | initial window width as a percentage of the screen; the height follows the display aspect ratio |
| `longEdgePercent` | 75 | longer edge of the virtual display as a percentage of the screen's longer edge; the shorter edge keeps its real size |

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
  main display and system back gestures stay with the main display. Back, rotate and window
  resizing live in the window chrome: the ⋮ menu has *Back* and *Rotate* buttons.
* The keyboard always stays on the main display. Giving a window's display its own IME makes IMMS build a second keyboard window context, and the configuration change reaches the keyboard before that window is attached, which crashes some IMEs. The app in the window still owns the input connection, so typing goes to the window while the keyboard is drawn on the main display.
* The virtual display is pinned to fullscreen (`IWindowManager#setWindowingMode`) so apps never
  fall back to the Android 17 desktop/taskbar shell inside a window.
* Android 17 changes the argument lists of several hidden interfaces; all calls degrade to a
  logged no-op if a symbol cannot be resolved.
* If the system refuses to move a task onto the virtual display, the module falls back to
  launching the activity with `ActivityOptions#setLaunchDisplayId`.
* CI verifies the module compiles against Android 17 (SDK 37) and that the signed APK contains
  the libxposed descriptors; behavioural testing happens on a physical LineageOS 24 device.

## License

GPL-3.0, inherited from YAMF / Mi-FreeForm. See [LICENSE](LICENSE).

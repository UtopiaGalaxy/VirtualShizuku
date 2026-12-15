# BlackBox - Virtual Engine

<p align="center">
  <img src="assets/usage.gif" alt="BlackBox Banner" width="100%"/>
</p>

BlackBox is a virtual engine that allows you to clone and run virtual applications on Android devices without installing APKs. This project works on Android 5.0 to 14.0+ and supports multiple architectures (ARM64, ARMv7, x86).

The shipped app is branded **PixelBox** (application ID `io.lq.pixelbox`); the engine and its Java
packages keep the BlackBox name.

## Overview

This enhanced edition includes bug fixes, stability improvements, and Android 14+ compatibility tailored for modern devices.

### Key Features

*   **Virtual App Cloning**: Run multiple instances of applications.
*   **Sandboxed Environment**: Isolated process execution.
*   **No Root Required**: Runs entirely in userspace.
*   **Multi-Architecture**: Support for 32-bit and 64-bit apps.
*   **Device Spoofing**: Modify device information for virtual apps.
*   **Fake Location**: Spoof GPS coordinates.
*   **Pixel-Style Sandbox Launcher**: The app opens into a Pixel-like home screen for the apps installed in the sandbox (clock widget, app grid, search pill, dock and an app drawer); the settings screen is a normal app icon on it.
*   **Material 3 + Monet**: The UI uses Material 3 color roles and components. On Android 12+ it
    follows the system Monet/dynamic palette; older devices use the teal fallback palette from the
    app icon.

## Privacy Sandbox

`develop` adds per-app GrapheneOS-style privacy controls (storage scopes, contact scopes,
virtual clipboard, disguised permissions, per-app fingerprint, network toggle/proxy/tracker
blocking, app list hiding, intent isolation, duress wipe, ephemeral apps, FLAG_SECURE and an
app lock with calculator disguise). See [PRIVACY.md](PRIVACY.md) for the full feature
matrix and the documented limitations.

Open it from **App manager -> long-press an app -> Privacy sandbox**; the lock/disguise settings
are in **Settings -> App lock & disguise**.

## Launcher Home

Opening the app now shows a Pixel-inspired launcher for the BlackBox sandbox, and the PixelBox
settings screen is a regular app icon on the home screen.

### What you get

*   **Sandbox home screen**: clock / at-a-glance widget (tap to open the clock app), a 4-column
    grid of sandbox apps, a rounded search pill and a dock. Every space (BlackBox user) is
    scanned; an app installed in several spaces is listed once per space, with a colored badge
    showing the space number on the bottom end corner of its icon.
*   **App drawer**: swipe up anywhere on the home screen, or tap the search pill. Every launchable
    sandbox app is listed alphabetically (locale-aware collation) and can be filtered by name or
    package.
*   **Starting apps**: icons call `BlackBoxCore.launchApk(package, userId)`, so the sandbox
    environment, spaces and cloning behavior are unchanged.
*   **PixelBox settings icon**: pinned as the first icon on the home screen. It opens
    `SettingActivity` directly (GMS, root hiding, daemon, VPN, flag secure, logs).
*   **App manager**: because the settings icon goes straight to settings, the management UI
    (`MainActivity` - import APKs, spaces, fake location) is reached from
    `Settings -> App manager`, from the long-press menu of the settings icon, or from the home
    screen long-press menu. `WelcomeActivity` still prepares the app list before `MainActivity`,
    so the install picker keeps working. Sandbox apps are listed as rows (icon, app name, package
    name) and can still be reordered by dragging. The toolbar overflow menu was removed; fake
    location and the current project source link now live in the settings screen. The app manager
    toolbar has a back arrow (and system back works as usual) to return to the launcher.
*   **Starting feedback**: tapping an app - on the launcher or in the app manager - opens the same
    Material 3 loading page (icon, "Starting <app>", progress indicator and a text cancel button)
    that stays in front until the sandbox app takes over. Bcore's own launch screen is disabled in
    `BlackBoxLoader` (`isEnableLauncherActivity() = false`) so the user no longer sees two loading
    pages in a row. Install/uninstall operations use a matching Material 3 progress dialog.
*   **Returning to the launcher**: sandbox apps run in their own tasks and appear in the system
    recents (labelled `[B0]AppName`), and the launcher itself is no longer excluded from recents.
    While a sandbox app runs, a low priority "Back to launcher" notification is available as a
    one-tap way home, no matter how deep the app's back stack is.
*   **Home screen editing**: until you edit it, the home screen auto-fills with up to seven sandbox
    apps, so newly installed apps show up immediately. Long-press an icon to open, add/remove it
    from Home, or uninstall it (with confirmation). Long-press empty space for the app drawer,
    app manager or wallpaper picker.
*   **Home app (optional)**: the launcher declares the `HOME` category, so it can be picked as the
    device home app. It is not forced; the system chooser decides.
*   Sandbox icons come from the BlackBox package manager, are masked to rounded squares, load off
    the main thread and are cached with a byte cap. The system wallpaper is rendered behind the UI
    with a gradient fallback and readability scrim.
*   **Motion**: home icons and the dock stagger in on first load, the clock/search pill fade in,
    icons use a press-scale state animator, and activity changes use short Material page
    transitions. The app manager fades/raises its content and applies a subtle page transformer.
*   **Settings**: category headers and each preference use Material 3 typography and rounded
    `colorSurfaceContainer` cards; switches are `MaterialSwitch` controls. "App manager", tools,
    behavior toggles and the project source link are the remaining entries.
*   The home layout is stored in `blackbox_launcher_v2` preferences once you edit it.

### Files

*   `app/src/main/java/top/niunaijun/blackboxa/view/launcher/LauncherActivity.kt` - home screen,
    drawer, gestures, insets, sandbox launching and menus.
*   `SandboxAppRepository.kt`, `LauncherApp.kt`, `LauncherPrefs.kt`, `LauncherUserBadge.kt` -
    sandbox app listing across spaces, the app model, layout persistence and the space badges.
*   `AppIconLoader.kt`, `LaunchLoadingActivity.kt`, `LauncherWallpaperView.kt`, `DrawerAdapter.kt` -
    icon masking/caching, the shared launch loading page, wallpaper backdrop and drawer list.
*   `view/base/MaterialLoadingDialog.kt` + `dialog_material_loading.xml` - the Material 3
    install/uninstall progress dialog.
*   `app/src/main/res/layout/activity_launcher.xml`, `activity_launch_loading.xml` and the
    `item_*_app.xml` layouts, `bg_launcher_*.xml` / `bg_user_badge.xml` / `ic_launcher_search.xml`
    drawables, launcher colors, strings (en / zh-rCN / zh-rTW) and the launcher themes.
*   Launcher icon: the PixelBox Scatter mark - a half-hexagon dissolving into blue-violet pixels
    on a light lavender tile. Adaptive icon (`mipmap-anydpi-v26` / `-v33` with a monochrome
    silhouette) plus regenerated legacy PNGs for every density and round variants.
*   Material 3 resources: `values/themes.xml`, `values/colors.xml`, `values-night/colors.xml`,
    `res/anim/` and `res/animator/`; dynamic color is enabled in `App.kt`.
*   `app/src/main/res/xml/setting.xml`, `SettingFragment.kt` - "App manager" entry.
*   `app/src/main/AndroidManifest.xml` - `LauncherActivity` is the `MAIN`/`LAUNCHER` (and `HOME`)
    entry; `WelcomeActivity` is not exported and has no launcher filter.

The home screen layout is inspired by the Pixel Launcher and by open-source launchers such as
[Lawnchair](https://github.com/LawnchairLauncher/lawnchair) and
[Kvaesitso](https://github.com/MM2-0/Kvaesitso). All launcher code here is original and only uses
public Android APIs.

### Notes

*   The launcher shows the apps installed in the sandbox; apps installed on the device itself are
    not listed.
*   Sandbox apps are separate tasks in the host recents. If the launcher is selected as the
    default home app, pressing Home also returns to it directly.
*   The packaged APK is still built by the existing GitHub Actions workflow on push.

## Requirements

*   **Android Version**: Android 5.0 (API 21) or higher.
*   **RAM**: 2GB minimum recommended.
*   **Architecture**: ARMv7a, ARM64-v8a, x86.

## Build Instructions

### Prerequisites
*   Android Studio (Arctic Fox or newer)
*   JDK 17
*   Android SDK 34+
*   NDK (Version 29.0.13846066)

### Building from Source

```bash
# Clone the repository
git clone https://github.com/your-repo/NewBlackbox.git
cd NewBlackbox

# Build Debug APK
./gradlew assembleDebug

# Build Release APK
./gradlew assembleRelease
```

## Integration

To use BlackBox Core in your own project, add the AAR dependency:

```gradle
dependencies {
    implementation fileTree(dir: "libs", include: ["*.aar"])
}
```

Refer to `Docs.md` for detailed API documentation.

## Troubleshooting

*   **App Crashes**: Check logcat for UID mismatches or permission errors.
*   **Installation Failures**: Verify potential architecture mismatches or storage permissions.
*   **Android 15**: Ensure you are using the latest build which handles stricter security policies.

## Credits

*   **Main Developer**: ALEX502
*   **Original Framework**: VirtualApp, VirtualAPK
*   **Native Hooks**: Dobby, xDL
*   **Reflection**: BlackReflection, FreeReflection

## License

Copyright 2022 BlackBox

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
## VirtualShizuku / InjectADB

[中文版 README](README.zh-CN.md)

VirtualShizuku is a container-internal Shizuku-compatible layer for
PixelBox: virtual apps that expect Shizuku (shell-uid Binder access) get a
policy-gated, audited impersonation of the Shizuku service inside the
sandbox, without root or host ADB. The goal is broad compatibility with
Shizuku-based software in general — shell terminals, app managers and
freezers, installers, permission/AppOps tools, file managers, automation
agents, and environment/persona tools — not just one category.

Modules:

* `injectadb-api` — capability, policy and container contracts (pure Java).
* `virtualshizuku` — Virtual Shell, transactRemote router, UserService
  registry, agent capabilities (pure Java, unit-tested).
* `virtualshizuku-android` — `IShizukuService` impersonation, binder
  delivery to the virtual app's ShizukuProvider, authorization flow,
  `newProcess` via the Virtual Shell.
* `integration-pixelblackbox` — adapter from BlackBoxCore to the
  InjectADB container contract.
* `smoke` + `ci/` — on-device smoke APK and its no-Gradle build script;
  emulator CI covers API 23/29/33/34.

Design and status docs live in `docs/injectadb/`. Version floor is
API 23 (Android 6), with 11+ semantics as the design center and Android 10
as the main test device. Every
privileged capability is policy-checked and audited, so VirtualShizuku
cannot bypass PixelBox privacy controls (app-list hiding, storage
scopes, clipboard isolation, FLAG_SECURE).

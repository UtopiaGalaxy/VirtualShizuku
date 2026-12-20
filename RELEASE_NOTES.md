# Release Notes - NewBlackbox

## Version: 4.2.2 — Native file redirection for APK integrity checks (2026-12-21)

### Fixes

- Hook libc `open`, `open64`, `openat`, `openat64` and `__open_2` so native
  code inside a virtual app receives the same container path redirection as
  Java code. Previously native `open*` calls bypassed the IO map entirely.
- Map package-local APK spellings (`/data/data/<pkg>/base.apk`,
  `/data/user/<id>/<pkg>/base.apk`, `/data/app/<pkg>/base.apk`) and the host
  app's own `base.apk` to the virtual app's real `base.apk`. Native integrity
  checks such as AppOps' `JNI_OnLoad` signature verification now read the
  original guest APK instead of the host APK or a nonexistent path.
- Materialize a missing virtual `base.apk` for system-cloned apps at startup
  and log the app's `sourceDir`, `nativeLibraryDir` and class loader for
  diagnostics.

### Version

- `versionCode` 422, `versionName` 4.2.2.

## Version: 4.2.1 — Fix app Application initialization (2026-12-21)

### Fixes

- Fixed apps whose own `Application.onCreate` was skipped when
  `LoadedApk.makeApplication()` returned null: the container now retries with
  the declared Application class and the virtual package context instead of
  silently switching to a plain `android.app.Application`. This fixes the
  `rikka.appops` startup crash where the theme helper read a null
  `SharedPreferences` because `AppOpsApplication.onCreate` never ran.
- `Instrumentation.onException` now reports and surfaces the real error
  instead of silently swallowing it, and application creation logs the
  declared class and virtual process name for diagnostics.
- Keep `ActivityThread`'s bound process name in sync with the virtual process
  before app creation (used by apps that call `Application.getProcessName()`
  in their Application constructor).

### Version

- `versionCode` 421, `versionName` 4.2.1.

## Version: 4.2.0 — Paged Home, Launcher Motion and IceBox Fixes (2026-12-20)

### Launcher

- **Multi-page home**: the home icon grid now uses a horizontal `ViewPager2`
  with 16 apps per page and up to 6 pages. Adds page dots with animated
  width/alpha, a subtle scale/fade page transition, automatic page creation
  when adding apps beyond a full page, and jumping to the new app's page.
- **Direct long-press drag**: long-pressing a home icon starts dragging
  immediately. Neighbouring icons glide with a `DefaultItemAnimator`;
  the lifted icon scales up with haptic feedback and springs back on drop.
  PixelBox settings stays pinned at the first position and order is saved
  automatically.
- **Long-press menu timing**: holding a lifted icon without moving now opens
  the Material app menu automatically after 1.5s; releasing earlier opens it
  immediately, and dragging cancels the timer.
- **Motion polish**: slower layered app-drawer rise (480ms) with deeper start
  offset, Material easing for chrome and drawer transitions, staggered icon
  and dock entrance animations, and refined press feedback.
- **Home menu**: long-pressing an app or empty home space uses a Material
  bottom sheet with actions (open, add/remove home, uninstall, settings, wall
  paper, sort A-Z); uninstall confirmation uses Material dialogs.

### Material UI and app lock

- App Lock settings was rebuilt as a Material 3 screen with cards, switches,
  buttons and outlined password fields.
- App Lock's password screen now uses Material icon/input/button components
  while keeping the calculator disguise.
- Privacy settings dialogs were converted to `MaterialAlertDialogBuilder`;
  fake coordinates and proxy configuration use outlined
  `TextInputLayout` fields and Material radio buttons.
- Privacy / VirtualShizuku app lists and app selection rows show app icons.
- Added a **No Log** setting that stops host logcat capture and virtual app
  debug/crash log file writing.

### IceBox and Shizuku compatibility

- Generated `ApplicationInfo` objects now carry `FLAG_INSTALLED`, fixing empty
  IceBox app lists.
- Package-scoped `queryIntentActivities` resolves virtual apps through the
  container so launcher icons are reported correctly.
- Shizuku `startActivityAsUser` is supported by the binder proxy; container
  permission checks allow an app's own declared custom permissions, fixing
  IceBox dynamic-receiver crashes and app launching after freeze.

### Version

- `versionCode` 420, `versionName` 4.2.0.

## Version: 4.1.0 — Binder Proxy Coverage and Interactive Shell (2026-12-20)

### Phase 2.3: Binder proxy coverage (`transactRemote`)

- `RemoteTransactRouter` now routes `IPackageManager` writes
  (`setApplicationEnabledSetting`, `setApplicationHiddenSettingAsUser`,
  `setPackagesSuspendedAsUser`, `setPackageStoppedState`,
  `grantRuntimePermission`, `revokeRuntimePermission`),
  `IActivityManager` (`forceStopPackage`, `killBackgroundProcesses`,
  `killApplication`, `killApplicationProcess`, `killUid`,
  `killAllBackgroundProcesses`), `IWindowManager` (display size/density and
  rotation locks), `IInputManager` (`injectInputEvent`, `tryPointerSpeed`),
  `IClipboard` (`setPrimaryClip`, `getPrimaryClip`, queries and clear) and
  `IAppOpsService` writes (`setMode`, `setUidMode`, `resetAllModes`,
  `resetPackageOpsNoHistory`) directly onto the shared
  `VirtualPackageService`, `VirtualActivityService` and
  `VirtualSystemServices` instances used by the Virtual Shell, so shell and
  Binder paths observe the same state.
- Unsupported descriptors, transaction codes and method signatures fail with
  an explicit Binder exception. Nothing is forwarded to the real host system
  service and no operation reports success without mutating virtual state.
- Added a shell `clipboard get|set|clear` command and `wm rotation` query
  sharing the same clipboard/display state as the Binder proxies.
- `AidlParcelCodec` now matches AIDL's typed-object wire format (presence
  int + `Parcelable.writeToParcel`, no class name), so real
  `ShizukuBinderWrapper` AIDL clients interoperate with Parcelable arguments
  and results.
- Bcore's invocation proxies extend `android.os.Binder`, so Bcore system
  service proxies returned from `ServiceManager.getService` can be wrapped by
  `ShizukuBinderWrapper` and marshalled through `transactRemote` instead of
  being serialized as a null binder.

### Phase 2.4: Shell completeness (`newProcess`, environment, file transfer)

- `newProcess` now returns an asynchronous interactive `IRemoteProcess`:
  `getOutputStream()` streams stdin, `getInputStream()`/`getErrorStream()`
  deliver continuous stdout/stderr over pipes, and `waitFor`, `exitValue`,
  `alive`, `waitForTimeout` and `destroy` behave like a real process.
  Long-running commands start immediately and never block the `newProcess`
  Binder call.
- Added a pure-Java virtual shell interpreter used by `newProcess` and
  `VirtualShell.execute`: quoting/escapes, `$VAR`/`${VAR}`/`$?` expansion,
  environment assignments and `export`/`unset`/`env`, `cd`/`pwd`, `;`, `&&`,
  `||`, pipelines, and `<`/`>`/`>>`/`2>`/`2>>`/`2>&1`/`&>` redirections.
  Interactive `sh` preserves cwd/environment and exit status across lines;
  `sh -c` supports streaming stdin and correct exit codes.
- Added chunked file transfer (`MAX_TRANSFER_CHUNK` 256 KiB, well below the
  Binder transaction limit): Binder transactions
  `push-start/write/finish/abort`, `pull-start/read/finish`, `sync-list` and
  `file-root`, plus shell commands `push`, `pull`, `sync`, `external-root`
  for moving files between the external transfer root and the container.
  Oversized chunks, missing files and out-of-root paths fail explicitly.

### Acceptance program

- Added `/root/workspace/phase3-probe` (`Phase3Probe-v1.0-debug.apk`), a
  standalone in-container probe that drives the real Shizuku wire protocol
  to verify Binder-vs-shell state consistency for Phase 2.3 and interactive
  `newProcess`, pipes/redirection, long tasks and large-file push/pull/sync
  for Phase 2.4.

### Version

- `versionCode` 410, `versionName` 4.1.0.

## Version: App Manager Launch + Loading Cleanup (2026-12-12)

### Fixes

- App manager rows now open the same `LaunchLoadingActivity` as the home screen, with the row's
  icon and label. Launching from a foreground activity also fixes rows that stopped opening after
  Bcore's launch screen was disabled.
- Install/uninstall operations use `MaterialLoadingDialog` (a Material 3 card + progress
  indicator) instead of the old animated cat; `catloading-release.aar` was removed.
- Further reduce the Scatter icon to 76% around its center for more padding.
- Fix the Kotlin type error in the app manager failure toast (`getString(...)` instead of a
  resource id).


## Version: PixelBox Branding (2026-12-11)

### Changes

- App display name is now **PixelBox** (`app_name`, launcher task label and settings label), and
  the installed application ID is `io.lq.pixelbox`.
- The app manager's internal host-package fallback now reads the runtime host package instead of
  the old `top.niunaijun.blackbox` prefix.
- Settings: removed the "Send Logs" and "Telegram Group" entries. "Open Source" now shows and opens
  the current project URL, `https://github.com/UtopiaGalaxy/VirtualShizuku`.


## Version: Material 3 + PixelBox (2026-12-11)

### Improvements

#### One Loading Page
Starting a sandbox app used to show `LaunchLoadingActivity` and then Bcore's own launch screen.
The Bcore launch screen is now disabled in `BlackBoxLoader` (`isEnableLauncherActivity() = false`),
so the Material 3 loading page stays until the sandbox app is in front — no duplicate loading
page and no blank home flash.

#### Material 3, Monet And Motion
- The app theme is now `Theme.Material3.DayNight.NoActionBar` with a teal Material 3 palette
  (light and night resources).
- `DynamicColors.applyToActivitiesIfAvailable()` enables Monet/dynamic color on Android 12+.
- Launcher surfaces (search pill, drawer, ripples, space badges) use Material 3 color roles.
- Settings uses rounded Material 3 preference cards, MD3 typography and `MaterialSwitch` toggles.
- New loading page: Material card icon, circular progress indicator and text button, with an
  entrance animation.
- Launcher home icons/dock stagger in, chrome fades in, and icons use a press-scale state
  animator. The app manager animates its toolbar/list/FAB and uses a subtle page transformer.
- Short page transitions for activity changes.

#### New Scatter Icon
Replaced the icon with the Scatter direction: a half-hexagon dissolving into scattered pixels,
recolored in blue-violet on a light lavender tile. It includes an adaptive icon, a monochrome
silhouette for themed icons, a new splash mark and regenerated legacy PNGs.

#### Wallpaper
The app-private wallpaper copy and the in-app wallpaper picker were removed. The launcher again
renders the system wallpaper behind the UI and the wallpaper menu opens the system wallpaper
picker.


## Version: Launcher Follow-up (2026-12-11)

### Fixes

#### App Launch No Longer Ends On A Blank Launcher
`Bcore`'s launch screen used `R.layout.activity_launcher`, the same resource name as the host
launcher home. Resource merging replaced it with the host layout, so after the loading page the
launch screen displayed an empty launcher (no icons, no clock). The core splash layout is now
`activity_launch_splash.xml`, so it keeps showing the app icon, name and progress bar until the
sandbox app takes over.

#### App Manager Back Button
The app manager (`MainActivity`) toolbar now shows a back arrow that returns to the previous
screen/the launcher; system back behaviour is unchanged.


## Version: Launcher Polish (2026-12-11)

### Improvements

#### Loading Page That Stays
Tapping a launcher icon now starts `LaunchLoadingActivity`, a dedicated full-screen loading page
(icon, "Starting <app>", spinner, cancel) that remains in front until the sandbox app takes
over. It closes itself when it loses focus and gives up after a
timeout, so the empty home screen can no longer flash between the tap and the app.

#### App Manager Cleanup
- The toolbar overflow menu was removed from `MainActivity`.
- Fake location moved to Settings; the source link and Telegram group moved there too.
- The sandbox app list is a row list (icon, name, package name) with drag-to-reorder.

#### Per-Space Badges
Sandbox apps are listed once per space instead of once per package. When apps exist in more than
one space, each icon shows a small colored badge with the space number on its bottom end corner,
so the same app in different spaces is distinguishable.

#### New App Icon
Replaced the launcher icon with an adaptive icon (rounded tiles on a dark blue gradient, teal
accent tile) plus regenerated legacy PNGs for every density, including round variants and a
monochrome layer for themed icons (Android 13+).

**Files Changed:**
- `app/src/main/java/top/niunaijun/blackboxa/view/launcher/LaunchLoadingActivity.kt` (new),
  `LauncherUserBadge.kt` (new), `LauncherActivity.kt`, `SandboxAppRepository.kt`,
  `DrawerAdapter.kt`
- `app/src/main/java/top/niunaijun/blackboxa/view/main/MainActivity.kt`,
  `view/setting/SettingFragment.kt`
- `app/src/main/res/layout/activity_launch_loading.xml`, `item_*_app.xml`,
  `drawable/bg_user_badge.xml`, launcher icon resources
- `app/src/main/AndroidManifest.xml`, `res/xml/setting.xml`, strings (en / zh-rCN / zh-rTW)

---

## Version: Launcher Usability Update (2026-12-11)

### Improvements

#### App Manager Uses A List
The sandbox app list in the management UI (`AppsFragment`) is now a vertical list instead of a
4-column grid. Each row shows the icon, app name and package name, and drag-to-reorder keeps
working.

#### Loading Page Instead Of A Blank Screen
- The launcher shows a "Starting <app>" overlay (app icon, name, spinner) immediately after an
  icon is tapped.
- The BlackBox launch screen (`Bcore` `LauncherActivity`) calls `setContentView` before its
  package queries and now shows the app icon, name and an indeterminate progress bar right away,
  removing the blank white window.

#### Return To The Launcher / System Recents
- `LauncherActivity` is no longer `excludeFromRecents`, so the launcher task can be picked from
  the system recents.
- Sandbox apps already launch in their own tasks (`MULTIPLE_TASK` / `NEW_DOCUMENT` in
  `ActivityStack`), with a per-app task description, so the host recents can switch between them.
- While a sandbox app runs, a low priority notification with a "Back to launcher" action is
  posted; tapping the notification or the action brings the launcher back. The notification is
  cancelled when the launcher resumes.
- The launcher task description is set to "BlackBox Home" for the recents card.

**Files Changed:**
- `app/src/main/java/top/niunaijun/blackboxa/view/apps/AppsAdapter.kt`,
  `AppsFragment.kt`, `app/src/main/res/layout/item_app.xml`
- `app/src/main/java/top/niunaijun/blackboxa/view/launcher/LauncherActivity.kt`,
  `SandboxSessionNotifier.kt` (new)
- `app/src/main/res/layout/activity_launcher.xml`,
  `app/src/main/res/drawable/ic_notification_sandbox.xml` (new)
- `app/src/main/AndroidManifest.xml`
- `Bcore/src/main/java/top/niunaijun/blackbox/app/LauncherActivity.java`,
  `Bcore/src/main/res/layout/activity_launcher.xml`
- strings (en / zh-rCN / zh-rTW)

---

## Version: Sandbox Launcher Home (2026-12-11)

### New Features

#### Pixel-Style Launcher For The Sandbox
The app no longer opens straight into the app-management list. It now opens a Pixel-inspired
home screen that lists the applications installed inside the BlackBox sandbox:

- Clock / at-a-glance widget (opens the clock app on tap)
- 4-column sandbox app grid, rounded search pill and a dock
- Swipe-up app drawer with live search by name or package
- Every space (BlackBox user) is scanned; an app installed in several spaces is shown once and
  started in the lowest space

#### Settings Icon Opens Settings Directly
The first home screen icon ("BlackBox Settings") starts `SettingActivity` directly, without the
`WelcomeActivity` splash/bridge. The app manager (`MainActivity`, where APKs are imported and
spaces, GMS and fake location live) is still reachable:

- Settings screen -> "App manager"
- Long-press the settings icon -> "App manager"
- Long-press empty home space -> "App manager"

`WelcomeActivity` is still used by these paths so the install picker list is prepared.

#### Launcher Details
- Sandbox apps are started with `BlackBoxCore.launchApk(package, userId)`.
- Home screen auto-fills with up to seven sandbox apps until the user edits it; after that the
  layout is persisted (`blackbox_launcher_v2` preferences). The dock shows up to four apps that
  are not on the home screen.
- Long-press menus: open / add to Home / remove from Home / uninstall (with confirmation);
  long-press empty space for the drawer, app manager or wallpaper picker.
- `LauncherActivity` is the `MAIN`/`LAUNCHER` entry and also declares the `HOME` category, so it
  can optionally be picked as the device home app.
- Sandbox icons come from the BlackBox package manager, adaptive icons are masked to rounded
  squares, icons load off the main thread with a byte-capped cache.
- Strings for English, Simplified Chinese and Traditional Chinese.

**Files Changed:**
- `app/src/main/java/top/niunaijun/blackboxa/view/launcher/*`
- `app/src/main/java/top/niunaijun/blackboxa/view/setting/SettingFragment.kt`
- `app/src/main/res/layout/activity_launcher.xml`, `item_home_app.xml`, `item_dock_app.xml`,
  `item_drawer_app.xml`
- `app/src/main/res/drawable/bg_launcher_*.xml`, `ic_launcher_search.xml`
- `app/src/main/res/xml/setting.xml`
- `app/src/main/res/values{,-zh-rCN,-zh-rTW}/strings.xml`, `values/colors.xml`,
  `values/themes.xml`
- `app/src/main/AndroidManifest.xml`

---

## Version: Latest Build (2026-01-31)

---

### New Features

#### VPN Network Mode Toggle
Added a new setting to choose between VPN and normal network mode for sandboxed apps.

- **Location:** Settings → Others → Use VPN Network
- **Default:** OFF (normal network mode)
- When enabled, traffic is routed through BlackBox's VPN service
- Requires app restart to take effect

**Files Changed:**
- `app/src/main/java/top/niunaijun/blackboxa/view/main/BlackBoxLoader.kt`
- `app/src/main/java/top/niunaijun/blackboxa/view/setting/SettingFragment.kt`
- `app/src/main/res/xml/setting.xml`
- `app/src/main/res/values/strings.xml`
- `Bcore/src/main/java/top/niunaijun/blackbox/app/configuration/ClientConfiguration.java`
- `Bcore/src/main/java/top/niunaijun/blackbox/BlackBoxCore.java`

#### Device Information Logging
Added comprehensive device info header in logcat for easier debugging:
- Android version, SDK level, security patch
- Device manufacturer, brand, model, hardware
- Supported CPU/ABIs (32-bit and 64-bit)
- Memory info (heap usage)
- App version and package info
- Build fingerprint and timestamps

---

### Bug Fixes

#### VPN Permission Fix
**Problem:** VPN service failed to establish interface (`builder.establish()` returned null).

**Root Cause:** Android requires `VpnService.prepare()` to be called from an Activity before VPN can be established.

**Solution:** Added VPN permission request to `MainActivity.kt` on app launch.

**Files Changed:**
- `app/src/main/java/top/niunaijun/blackboxa/view/main/MainActivity.kt`

---

#### Android 10 Black Screen Fix
**Problem:** Apps would show a black screen and timeout on Android 10 (API 29).

**Root Cause:** 
- `BRAttributionSource.getRealClass()` returns `null` on Android < 31
- `SystemProviderStub.invoke()` crashed calling `.getName()` on null class
- `ClassInvocationStub.injectHook()` crashed when `getWho()` returned null

**Solution:**
- Added null checks in `SystemProviderStub.java` for API version checks
- Added null check in `ClassInvocationStub.java` to skip hooks when services don't exist

**Files Changed:**
- `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/context/providers/SystemProviderStub.java`
- `Bcore/src/main/java/top/niunaijun/blackbox/fake/hook/ClassInvocationStub.java`

---

### Removed Features

#### Xposed Framework Support
- Removed `BXposedManagerService` and related AIDL interfaces
- Removed "Install Xposed Module" UI and Settings entries
- Cleaned up Xposed-related flags and package checks

---

### Stability Improvements

#### Anti-Detection Native Hook Stability
- Removed `LOGD` calls from critical native hooks to prevent infinite recursion
- Fixed syntax errors in hook implementations
- Hooks now silently return `ENOENT` for blocked paths

---

### Known Issues

#### Oppo/ColorOS Thermal Stats Error
On Oppo/ColorOS devices, you may see errors like:
```
OppoThermalStats: PackageManager$NameNotFoundException: top.niunaijun.blackboxa:p0
```
**This is harmless** - it's an Oppo system bug where their thermal management incorrectly uses process names (with `:p0` suffix) instead of package names. The app works normally.

---

### Compatibility

| Android Version | Status |
|-----------------|--------|
| Android 10 (Q)  | ✅ Fixed |
| Android 11 (R)  | ✅ Supported |
| Android 12 (S)  | ✅ Supported |
| Android 13 (T)  | ✅ Supported |
| Android 14 (U)  | ✅ Supported |
| Android 15+     | ✅ Supported |

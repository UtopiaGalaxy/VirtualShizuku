# Phase 0 audit: PixelBlackbox (develop)

Read-only audit, 2026-12-13. Repository `loongqing/PixelBlackbox`,
privacy branch `develop` (head at audit time: `c5dd1cd`). The shipped app
is PixelBox (`io.lq.pixelbox`); engine packages keep the BlackBox name
(`top.niunaijun.blackbox`). Android 5.0-14+, JDK 17, SDK 34+, NDK 29.

## Injection points (already exist, no core change needed to start)

- `BActivityThread.handleBindApplication(packageName, processName)` drives
  virtual process startup, with lifecycle hooks dispatched to
  `AppLifecycleCallback`s registered on `BlackBoxCore`:
  `beforeCreateApplication`, `beforeApplicationOnCreate`,
  `afterApplicationOnCreate`. Registering one callback is enough to load
  the InjectADB client into every virtual process before app code runs.
- `HookManager.init()` registers ~70 `IInjectHook` proxies
  (`BinderInvocationStub`-based): activity/package/appops/clipboard/window/
  settings/location/telephony/wifi/... This is the single interception
  layer InjectADB should extend, not duplicate.
- Identity helpers exist: `BActivityThread.getBUid()/getUid()/getUserId()`,
  `UIDSpoofingHelper`, `BlackBoxCore.resolveUidForOperation()`.

## Virtual services (already exist)

- `core/system/am/BActivityManagerService` (+ ActivityStack, TaskRecord,
  ActiveServices, BroadcastManager) behind `BActivityManager`.
- `core/system/pm/BPackageManagerService` + `BPackageInstallerService`
  (+ installer executors) behind `BPackageManager`.
- `BlackBoxCore` facade: `launchApk`, `installPackageAsUser`,
  `uninstallPackageAsUser`, `getInstalledPackages/Applications`,
  `stopPackage`, `clearPackage`, `isInstalled`, `getService(name)`,
  multi-user spaces (`getUsers/createUser/deleteUser`).
- `core/IOCore` + `PathNormalizer` for path redirection; privacy branch
  adds storage/contact scopes, `ProviderScopeFilter`, `PrivacyRuntime`,
  `SettingsSpoof`, `VirtualClipboard`, sensor/network/native hooks.

## What InjectADB must add (not present today)

1. Shizuku protocol impersonation: intercept acquisition of
   `IShizukuService` (ContentProvider/Binder) in virtual processes,
   permission flow, consistent shell-uid identity answers.
2. Virtual Shell: parser/router for `pm/am/cmd/settings/appops/dumpsys/
   input/screencap/uiautomator/logcat` onto the services above.
3. `bindUserService` simulation and `newProcess` RemoteProcess semantics.
4. Cross-process bus hub in the server process (`BlackBoxCore.getService`
   is the natural registration point), with large-payload transfer via
   files/shared memory.
5. Policy gate + audit integration with the privacy panel; compat profile
   defaults for compatibility testing.
6. Agent surface: input injection, UI-tree dump incl. dialogs/popups,
   screenshot with redaction.

## Risks / unknowns

- Top-activity state: ActivityStack exists, but a real-time
  foreground package/process/activity feed for bus routing needs verifying.
- Hidden-API AIDL shapes for BinderWrapper targets across Android
  versions; the existing proxies cover the app-facing side, not
  shell-uid-facing transactions.
- `develop` moves fast (multiple commits/day); integration should pin a
  base commit and rebase deliberately.

# transactRemote Binder routing

Shizuku's `ShizukuBinderWrapper` turns a wrapped `IBinder` call into
`IShizukuService.transactRemote`. `VirtualShizukuService` unpacks the target
binder, target transaction code, flags and the inner AIDL Parcel, then asks
`RemoteTransactRouter` to route it by descriptor.

## Safety model

The router never forwards a transaction to the real target binder. Every
handler works on the container's own virtual services or on an explicitly
verified Bcore proxy.

`VirtualProxyTransactHandler` has two paths:

1. **Direct methods** (`IPackageManager` writes, `IActivityManager`,
   `IWindowManager`, `IInputManager`, `IClipboard`, `IAppOpsService` writes)
   are served by the pure-Java `VirtualBinderOperations` for any target
   `IBinder` whose interface descriptor matches a registered descriptor. The
   handler decodes AIDL arguments with `AidlParcelCodec`, mutates the shared
   `VirtualPackageService` / `VirtualActivityService` /
   `VirtualSystemServices` and writes a typed AIDL reply. The target binder is
   never invoked or forwarded.
2. **Proxy read methods** (`IPackageManager.getPackageInfo`,
   `getApplicationInfo`, `getInstalledPackages`, `getInstalledApplications`,
   `getPackagesForUid`; `IAppOpsService.checkPackage`, `checkOperation`,
   `checkOpNoThrow`) keep the original Bcore path and only run when:
   - the target's concrete class is the exact known Bcore proxy
     (`IPackageManagerProxy` / `IAppOpsManagerProxy`);
   - the AIDL transaction code resolves from the framework
     `<Interface>$Stub.TRANSACTION_*` fields;
   - the method is allowlisted;
   - Bcore has an enabled `MethodHook` for that method.

   The method is invoked on the typed proxy returned by
   `queryLocalInterface(descriptor)`, never on the base binder.

Unsupported descriptors, unknown codes, unsupported method signatures,
argument/type mismatches and unhooked proxy methods return "not handled", and
`VirtualShizukuService` writes an explicit Binder exception
(`SecurityException: VirtualShizuku: remote transact not routed yet: ...`).
No handler ever returns a fake success or partial reply. `DENIED_BY_POLICY`
is final and never falls through to another handler.

## AIDL wire compatibility

`AidlParcelCodec` matches AIDL's typed-object format for Parcelable
arguments/results: a presence `int` followed by `Parcelable.writeToParcel`
(no class name), and `CREATOR.createFromParcel` on read. Parcelable arrays use
`writeTypedArray`/`createTypedArray`. Unsupported signatures fail closed
before the reply is touched.

Bcore's `ClassInvocationStub` extends `android.os.Binder` so its
`BinderInvocationStub` proxies can be marshalled by `Parcel.writeStrongBinder`
when an app wraps a Bcore proxy in `ShizukuBinderWrapper`. In the same
process `readStrongBinder()` returns the original proxy object, preserving the
exact-class verification for proxy reads.

## Supported methods (Phase 2.3)

Capabilities are resolved per method before the policy check (descriptor
default in parentheses).

### `android.content.pm.IPackageManager` (`PACKAGE_VISIBILITY`)

Direct:
- `setApplicationEnabledSetting` — maps `STATE_DEFAULT`/`STATE_ENABLED` to
  enabled and `STATE_DISABLED*` to disabled via `VirtualPackageService`;
  rejects unknown/system packages and non-primary users explicitly.
- `getApplicationEnabledSetting`
- `setApplicationHiddenSettingAsUser` / `getApplicationHiddenSettingAsUser`
  — shared hide state (`pm hide`/`unhide`).
- `setPackagesSuspendedAsUser` — shares the freeze/suspend state with
  `pm suspend`/`unsuspend`, returns the names that failed.
- `isPackageSuspendedForUser`
- `setPackageStoppedState` — force-stops through `VirtualActivityService`.
- `grantRuntimePermission` / `revokeRuntimePermission` — validates that the
  package is installed and requested the permission, writes the same
  permission store as `pm grant`/`revoke`.

Proxy reads (unchanged): `getPackageInfo`, `getApplicationInfo`,
`getInstalledPackages`, `getInstalledApplications`, `getPackagesForUid`.

### `android.app.IActivityManager` (`APP_SCHEDULING`)

`forceStopPackage`, `forceStopPackageEvenWhenStopping`,
`killBackgroundProcesses`, `killApplicationProcess`, `killApplication`,
`killUid`, `killAllBackgroundProcesses` all route to
`VirtualActivityService.forceStop`/`VirtualPackageService.packagesForUid`.

### `android.view.IWindowManager` (`SETTINGS_WRITE`)

Display 0 only:
- `setForcedDisplaySize` / `clearForcedDisplaySize`
- `setForcedDisplayDensityForUser` / `clearForcedDisplayDensityForUser`
- `getBaseDisplayDensity`
- `freezeRotation`, `freezeDisplayRotation`, `thawRotation`,
  `thawDisplayRotation`, `isRotationFrozen`, `isDisplayRotationFrozen`,
  `getDefaultDisplayRotation`

State lives in `VirtualDisplayService`/`VirtualDeviceState` and is persisted,
so `wm size`, `wm density` and `wm rotation` report the same values.

### `android.hardware.input.IInputManager` (`INPUT_INJECTION`)

- `injectInputEvent` — `KeyEvent` DOWN injects through the shared device sink
  (the same path as `input keyevent`); `MotionEvent` DOWN/UP become
  tap/swipe; the action UP of a key event does not inject twice.
- `tryPointerSpeed` — validates -7..7.
All other methods fail explicitly.

### `android.content.IClipboard` (`CLIPBOARD`)

`setPrimaryClip`, `getPrimaryClip`, `getPrimaryClipDescription`,
`hasPrimaryClip`, `hasClipboardText`, `clearPrimaryClip` use the
per-package `VirtualClipboardService` (backed by Bcore's
`VirtualClipboard`), shared with the shell `clipboard get|set|clear`.
The verified requesting package is used instead of the claimed
`callingPackage`. Listener registration, `setPrimaryClipAsPackage`,
`getPrimaryClipSource` and notification toggles fail explicitly.

### `com.android.internal.app.IAppOpsService` (`APP_OPS_READ` default)

Direct writes (`APP_OPS_WRITE`):
- `setMode`, `setUidMode` (resolves virtual package by appId uid),
  `resetAllModes`, `resetPackageOpsNoHistory` — share
  `VirtualAppOpsService`/`VirtualAppOpsStore` with `appops set/get/reset`.

Proxy reads (unchanged): `checkPackage`, `checkOperation`,
`checkOpNoThrow`. `getOpsForPackage` and other methods fail explicitly.

## Adding a target

1. Confirm the AIDL method/transaction shape from the framework interface
   (`Class.forName(descriptor)` + `Stub.TRANSACTION_*`) and the Bcore proxy
   class if a read still needs the proxy path.
2. Prefer adding the operation to `VirtualBinderOperations` and backing it by
   the shared service used by the corresponding shell command, so both paths
   stay consistent.
3. Extend `AidlParcelCodec` only for signature types actually needed and keep
   unsupported types failing closed.
4. Add pure-Java `BinderOpsTest` coverage (capability, success, explicit
   failure) and, for wire format changes, `BinderSmoke`.

The Phase 3 acceptance probe (`/root/workspace/phase3-probe`) drives the real
`transactRemote` wire protocol on a device and checks shell/Binder state
consistency for these descriptors plus the Phase 2.4 shell features.

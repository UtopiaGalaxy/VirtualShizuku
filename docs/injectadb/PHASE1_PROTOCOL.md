# Phase 1: Shizuku protocol impersonation

Implemented in `virtualshizuku-android/`, compiled against android-34
`android.jar` (API 23 floor is a runtime concern; no post-23 APIs used).

## How a virtual app gets the binder

Real Shizuku: server calls `ContentProvider.call("sendBinder")` on the
app's `<package>.shizuku` authority with a `BinderContainer` parcelable.
VirtualShizuku does exactly the same from the host process
(`BinderDelivery`), relying on PixelBox's provider proxy to route the call
into the virtual app. The parcelable class is wire-compatible
(`moe.shizuku.api.BinderContainer`, single strong binder).

## IShizukuService surface

Transaction codes are FIRST_CALL_TRANSACTION + AIDL id; `transactRemote`
is code 1 and not in the AIDL. Implemented:

- `getVersion` → 13, `getUid` → 2000, `getSELinuxContext` → `u:r:shell:s0`
  (consistent shell identity everywhere)
- `attachApplication` (v13 Bundle form and legacy v12 form) → registers
  the client callback, replies via `bindApplication` with version/uid/
  secontext/permission state, which is what makes
  `Shizuku.addBinderReceivedListener` fire and `pingBinder()` pass
- `requestPermission` / `checkSelfPermission` /
  `shouldShowRequestPermissionRationale` → host-UI prompt callback,
  result dispatched to the client; grants persisted by integration layer
- `newProcess` → runs through the Virtual Shell, returns an
  `IRemoteProcess` stub replaying stdout/stderr/exit code over pipes
- `getSystemProperty` / `setSystemProperty` → virtual property store
  (integration will back this with the per-app fingerprint)
- `addUserService` / `removeUserService` → returns -1 (not running)
  until Phase 4; never fakes success
- `exit` → no-op, must never kill the host process
- `transactRemote` (BinderWrapper) → routed to a handler by target
  descriptor; default denies. Blind forwarding to real system services
  would leak host identity and bypass virtualization, so Phase 3
  dispatches to virtual services / policy-filtered proxies instead.

## Identity caveat

Inside a sandbox, `Binder.getCallingUid()` is the host app uid, not the
virtual app's. The service maps calling pid → attached package name; the
integration layer must cross-check that mapping against the container's
process table so a virtual app cannot attach as another package.

# transactRemote Binder routing

Shizuku's `ShizukuBinderWrapper` turns a wrapped `IBinder` call into
`IShizukuService.transactRemote`. `VirtualShizukuService` unpacks the target
binder, target transaction code, flags and the inner AIDL Parcel, then asks
`RemoteTransactRouter` to route it.

## Safety model

The router never forwards a transaction to the real target binder. A
handler must opt in by descriptor. For the first batch
(`android.content.pm.IPackageManager`) `VirtualProxyTransactHandler` calls a
method only when all of these hold:

1. The target's interface descriptor matches the configured descriptor.
2. The target's concrete class is the exact known Bcore proxy class
   (`top.niunaijun.blackbox.fake.service.IPackageManagerProxy`).
3. The AIDL transaction code resolves from the framework
   `<Interface>$Stub.TRANSACTION_*` fields to an explicitly allowlisted method
   name; ambiguous overloads fail closed.
4. Bcore's `ClassInvocationStub` has an enabled `MethodHook` for that method
   name, so an unhooked method cannot fall through to the base binder in
   `ClassInvocationStub.invoke`.
5. The method's parameter and return types are supported by
   `AidlParcelCodec`: primitives, `String`, `Parcelable` (including
   `PackageInfo`, `ApplicationInfo`, `ParceledListSlice`), their arrays and
   `String[]`.

The allowlisted method is invoked on the typed proxy returned by
`target.queryLocalInterface(descriptor)`. The reply is built in a temporary
Parcel (`writeNoException` + result) and appended only after success; a
target exception is encoded as a Binder exception. Any mismatch or
reflection/codec failure leaves the real reply untouched and returns
"not routed".

`RemoteTransactRouter` performs the policy check and audit before the handler
runs. `DENIED_BY_POLICY` is final and is not passed to the fallback
`RemoteTransactHandler`.

## Supported in Phase 3A

`IPackageManager` with `Capability.PACKAGE_VISIBILITY`:

- `getPackageInfo`
- `getApplicationInfo`
- `getInstalledPackages`
- `getInstalledApplications`
- `getPackagesForUid`

These are read-only compatibility queries. Bcore's existing package hook
semantics are preserved, including its own handling of container-visible
packages; the handler itself never accesses the base binder.

## Adding a target

1. Confirm the Bcore proxy class and exact descriptor in
   `Bcore/.../fake/service/*Proxy.java` and its `replaceSystemService` name.
2. Add a static `Config` entry in `VirtualProxyTransactHandler` with the exact
   proxy class name and an explicit method/capability allowlist.
3. Extend `AidlParcelCodec` only for signatures actually needed; unsupported
   types continue to fail closed.
4. Add pure-Java router tests for capability resolution, Android smoke tests
   for the wire codec, and a device-level test with a Shizuku binder client.

The `BinderSmoke` self-test covers `AidlTransactionTable`, `AidlParcelCodec`
and the target-aware `TX_TRANSACT_REMOTE` plumbing; the Bcore proxy allowlist
itself requires a virtual-app process on a device.

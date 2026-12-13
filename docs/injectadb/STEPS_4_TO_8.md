# Steps 4-8 status

Code for steps 5-8 is in this repo, unit-tested (pure Java) and compiled
against android.jar. Step 4 has an adapter; wiring it into the
PixelBlackbox Gradle build and validating on the Honor V10 / emulator CI
is the remaining integration work, because that needs the PixelBlackbox
build environment and a device.

- Step 4 integration: `integration-pixelblackbox/PixelBlackboxContainer`
  adapts BlackBoxCore (audit-verified method names) to VirtualContainer.
  Still needed in the PixelBlackbox build: module dependency, lifecycle
  callback registration, binder delivery timing, permission prompt UI +
  persistence, foreground-package feed from ActivityStack.
- Step 5 Virtual Shell completion: pm grant/revoke/hide/unhide/dump/
  uninstall, cmd appops/activity/input, appops get/set/reset,
  settings list, am startservice/broadcast, service list, wm size.
- Step 6 transactRemote routing: `RemoteTransactRouter` dispatches by
  descriptor with policy + audit; unknown descriptors denied, never
  forwarded to real system services. Per-descriptor handlers that marshal
  Parcel arguments for IPackageManager/IActivityManager/etc. are the
  next layer, to be written against each Android version's AIDL shapes
  and validated on device/CI.
- Step 7 UserService: `UserServiceRegistry` with add/peek/remove/daemon
  semantics; VirtualShizukuService parses UserServiceArgs bundles and
  delivers the binder via IShizukuServiceConnection.connected. The host
  that loads the service class in a container process is integration work.
- Step 8 Agent: `AgentCapabilities` policy gate in front of an injected
  DeviceBridge (tap/swipe/key/text/screenshot/UI tree with bounds checks
  and redaction hooks), wired as the Virtual Shell device sink.

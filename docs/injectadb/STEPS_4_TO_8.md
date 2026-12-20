# Steps 4-8 status

Code for steps 5-8 is in this repo, unit-tested (pure Java) and compiled
against android.jar. Step 4 has an adapter; wiring it into the
PixelBlackbox Gradle build and validating on the Honor V10 / emulator CI
is the remaining integration work, because that needs the PixelBlackbox
build environment and a device.

- Step 4 integration: `integration-pixelblackbox/PixelBlackboxContainer`
  is the single adapter source, included by the app build. Lifecycle
  registration, binder delivery, permission prompt UI and grant
  persistence are wired. The foreground-package feed comes from the debug
  agent registry. Phase 2.1 adds persistent freeze/hide state shared
  through Bcore's `VirtualPackageStateStore`; freezing stops the target
  process and blocks launches, and hiding removes the package from Bcore
  queries. Phase 2.2 adds installation sessions, split APK staging,
  replace/downgrade validation, `-g` permission grants, and `-k`
  data-preserving uninstall in the adapter.
- Step 5 Virtual Shell completion: pm grant/revoke/hide/unhide/dump/
  uninstall, cmd appops/activity/input, appops get/set/reset,
  settings list, am startservice/broadcast, service list, wm size.
  `pm path` returns the container APK path. Container-side grant/AppOps/
  hide are now backed by Bcore's permission/AppOps/package state stores;
  `pm grant/revoke` validates that the target is installed and requested
  the permission. `appops get/set/reset` persist through
  `VirtualAppOpsStore`; `appops write` and unsupported service operations
  still fail honestly. `pm install-create/write/commit/abandon` and
  `pm uninstall -k` are implemented; `suspend/unsuspend` currently share
  the freeze state.
- Step 6 transactRemote routing: `RemoteTransactRouter` dispatches by
  descriptor with policy + audit; unknown descriptors denied, never
  forwarded to real system services.
  Phase 3A provides target-aware routing, runtime `Stub.TRANSACTION_*`
  resolution, a common Parcel codec, and read-only `IPackageManager`
  support through enabled Bcore proxy hooks.
  Phase 2.3 (4.1.0) adds direct handlers for `IPackageManager` writes,
  `IActivityManager` force-stop/kill/suspend, `IWindowManager`,
  `IInputManager`, `IClipboard` and `IAppOpsService` writes. Direct
  handlers decode AIDL typed objects and mutate the shared
  `VirtualPackageService`/`VirtualActivityService`/`VirtualSystemServices`,
  so shell and Binder paths see one state; uncovered codes return explicit
  Binder exceptions. See `BINDER_ROUTING.md`.
- Step 7 UserService: `UserServiceRegistry` with add/peek/remove/daemon
  semantics; VirtualShizukuService parses UserServiceArgs bundles and
  delivers the binder via IShizukuServiceConnection.connected. The
  service class is loaded in the dedicated `:vshizuku` process; destroy
  is propagated to that process and the cached binder is dropped. The
  shim package identity is still process-global, so concurrent
  UserServices of different packages can race; non-daemon services are
  not yet auto-destroyed when their caller dies.
- Step 8 Agent: `AgentCapabilities` policy gate in front of an injected
  DeviceBridge (tap/swipe/key/text/screenshot/UI tree with bounds checks
  and redaction hooks), wired as the Virtual Shell device sink.

## Phase 2.4 shell completeness (4.1.0)

- `newProcess` returns an asynchronous `IRemoteProcess` backed by
  `VirtualShellProcess`: stdin/stdout/stderr pipes, continuous output,
  `waitFor`/`waitForTimeout`/`exitValue`/`alive`/`destroy`. `sh -c` runs a
  script; `sh` runs an interactive line-oriented shell preserving
  cwd/environment/exit status; other argv runs one command.
- A pure-Java `ShellInterpreter` implements quoting, `$VAR`/`${VAR}`/`$?`,
  `export`/`unset`/`env`, `cd`/`pwd`, `;`, `&&`, `||`, pipelines and
  `<`/`>`/`>>`/`2>`/`2>>`/`2>&1`/`&>` redirections.
- Chunked transfer: `VirtualFileTransfer` sessions enforce a 256 KiB chunk
  cap; IShizukuService transactions 200-208 expose root, push, pull and
  sync-list; shell commands `push`, `pull`, `sync`, `external-root` move
  files between the host app's external transfer root
  (`/sdcard/vshizuku-transfer`) and container paths.


## Stage 3 debug update

- Virtual app processes now start an injected `VirtualDebugAgent` in
  `Application` lifecycle, exposing its own view hierarchy, PNG screenshots
  and touch/key/text dispatch over a length-prefixed local socket.
- `:vshizuku` wires a `RemoteDebugDeviceBridge` into `AgentCapabilities`, so
  `input`, `screencap` and `uiautomator dump` operate on the foreground virtual
  app instead of real system binaries. `screencap` and `uiautomator dump`
  also write files through `VirtualContainer.resolveShellPath`.
- Each virtual app process now registers itself under
  `vshizuku-debug/agents/<pid>.agent`; `input`, `screencap` and
  `uiautomator dump` accept `--target <package>` and route to that
  package's live agent (falling back to the most recently resumed agent when
  no target is given). Stale records are dropped after a failed socket
  connect. See `CROSS_APP_AUTOMATION.md`.
- Foreground package is tracked by the agent registration feed and used by
  `topPackage()` / `dumpsys activity` and debug target selection.
- `android.util.Log.println_native` is hooked at the JNI layer; virtual app
  logs go to `<container system dir>/debug_logs/<package>.log` and are served
  by the `logcat` shim without host `READ_LOGS`.
- Added shims/handlers for file utilities (`ls`, `cat`, `stat`, `mkdir`, `rm`,
  `rmdir`, `mv`, `cp`, `chmod`, `readlink`, `realpath`, `find`, `grep`, `head`,
  `tail`, `wc`, `df`, `du`, `ps`, `pidof`, `kill`, `uname`, `date`, `sleep`,
  `test`, `[`, `true`, `false`, `printf`) and debug/system commands
  (`logcat`, `content`, `device_config`, `locksettings`, `ime`, `screenrecord`,
  `cmd notification/jobscheduler/deviceidle/shortcut/statusbar/wifi/connectivity`).
  Implemented commands run against container state; unsupported or privacy-
  sensitive ones return an explicit error instead of invoking host binaries.

## Background operation

- The host app enables the Bcore daemon by default (`mDaemonEnable = true`)
  and the `DaemonService` keeps its own foreground notification.
- `VirtualShizukuProcessService` (`:vshizuku`) is a `START_STICKY` foreground
  service with a low-importance notification and is started from the host
  main process, so the shell/UserService host can stay alive while no client
  is bound.
- A `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` receiver restarts `:vshizuku`
  after reboot or an app update; the host main process startup starts
  `:black`. OEM battery/autostart whitelisting is still recommended.

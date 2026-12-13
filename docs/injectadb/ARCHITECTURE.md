# Architecture

## Why this shape

Shizuku apps use three distinct surfaces, and compatibility needs all three:

1. **Shizuku protocol** — `IShizukuService` obtained via ContentProvider/
   Binder, permission request flow, `getUid()`, `bindUserService()`,
   `newProcess()` (RemoteProcess).
2. **System-service Binder proxies** — `ShizukuBinderWrapper` wrapping
   `IPackageManager`, `IActivityManager`, `IInputManager`, `IWindowManager`,
   `IAppOpsService`, clipboard, status bar, etc. Hidden-API AIDL shapes vary
   by Android version.
3. **Shell commands** — via `newProcess()` or a UserService: `pm`, `am`,
   `cmd`, `settings`, `appops`, `dumpsys`, `input`, `screencap`,
   `uiautomator`, `logcat`, `service call`, plain file access.

Proxying only surface 2 leaves most apps broken; surface 3 is where agent
and management apps actually live. Hence a Virtual Shell that parses and
routes commands instead of executing a real `sh`.

## Layers

```
virtual app (e.g. Operit, Hail)          target virtual app
        |  Shizuku API / shell                    ^
        v                                         | injected client
+---------------------------------------------------------------+
| VirtualShizuku: protocol impersonation + Virtual Shell        |
+---------------------------------------------------------------+
| InjectADB bus: cross-process routing (:p0 -> hub -> :p1),     |
| capability checks, audit, redaction                           |
+---------------------------------------------------------------+
| Policy engine (privacy profile)  |  Container core contracts  |
| grant/deny per app+capability    |  virtual AMS/PMS, IO core, |
|                                  |  top-activity tracking     |
+---------------------------------------------------------------+
```

## Policy is not optional

VirtualShizuku is a privileged role inside the container. Every capability
(package visibility, screenshot, clipboard, file access, input injection,
app scheduling) is checked against the privacy policy for the requesting
virtual app, and audited. Otherwise `pm list` defeats app-list hiding,
`screencap` defeats FLAG_SECURE, and shell file access defeats storage
scopes.

Profiles:
- **compat profile** (development/testing): privacy interferences that
  break Shizuku apps default to permissive, so compatibility failures are
  attributable to InjectADB, not policy.
- **privacy profile** (shipping privacy build): default deny, per-app
  VirtualShizuku grant in the privacy panel, screenshot/UI-tree redaction,
  human confirmation for high-risk actions (payment, deletion, sending).

## Known hard limits

- No host shell/root: host `/data`, global settings, other host apps are
  out of reach; paths redirect into container-private storage.
- Background VirtualDisplay rendering is constrained by SurfaceFlinger;
  start with foreground-container takeover.
- Native code that bypasses Java hooks (direct syscalls, NDK sensors,
  camera pipeline) cannot be fully mediated from user space.
- Hidden-API AIDL fragmentation across Android versions needs per-version
  stubs or reflective transaction-code routing.

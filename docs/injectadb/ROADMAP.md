# Roadmap

## Phase 0 — Audit (blocked on PixelBlackBox access)
- Injection point(s) in virtual process startup (BActivityThread or equiv.)
- Virtual AMS/PMS surface: install, freeze, force-stop, list, resolve
- Top-activity tracking; placeholder process model (:p0/:p1 routing)
- IO redirection roots; existing proxy inventory from the privacy branch
- Build system, Android version range, test device/ROM

## Phase 1 — Protocol impersonation MVP
- Virtual apps detect Shizuku running; permission grant flow works
- `getUid()` and identity answers are consistent with the virtual shell role
- Acceptance: a Shizuku demo/checker app reports "running + authorized"

## Phase 2 — Virtual Shell core
- Command parser/router; `pm`, `am`, `cmd`, `settings`, `appops` subset
- File path redirection (`/data/local/tmp`, `/sdcard/Android/data`, ...)
- Acceptance: aShell-style app runs the core command set against virtual apps
- Phase 2.1/2.2 implemented: real freeze/hide/AppOps/permission writes,
  adb-style install sessions with base + split APKs, replace/downgrade
  checks, `-g` grants, and `uninstall -k`. Device/emulator verification of
  split resource/native loading and the app corpus remains.
- Phase 2.4 implemented (4.1.0): interactive `newProcess` with streaming
  stdin/stdout/stderr, environment/cwd, pipelines/redirections and exit
  codes; chunked Binder push/pull/sync (256 KiB chunks) plus shell `push`,
  `pull`, `sync` and `external-root` commands.

## Phase 3 — System-service proxies
- `ShizukuBinderWrapper` targets in compatibility-matrix order:
  PMS, AMS, Input, Window, AppOps, Clipboard, ...
- Acceptance: first management app (e.g. Hail-class) freezes/unfreezes
- Phase 3A: target-aware `transactRemote` routing plus read-only
  `IPackageManager` (`getPackageInfo`, `getApplicationInfo`,
  `getInstalledPackages`, `getInstalledApplications`,
  `getPackagesForUid`) through an exact, hook-verified Bcore proxy.
- Phase 2.3 implemented (4.1.0): direct `transactRemote` handlers for PMS
  writes, AMS force-stop/kill/suspend, Window display/rotation, Input
  injection, Clipboard and AppOps writes share the Virtual Shell services;
  unimplemented codes fail with explicit Binder exceptions.

## Phase 4 — UserService simulation
- `bindUserService()` starts the service in a virtual/host-service process
  with injected hooks; Binder returned to the caller
- Acceptance: an app that keeps a resident UserService works end to end

## Phase 5 — Agent capabilities
- Input injection, UI-tree dump (incl. dialogs/popups), screenshot
  (PixelCopy; shared-memory/file transfer to avoid Binder size limits)
- Redaction + high-risk confirmation hooks in the bus
- Acceptance: agent app sees and operates a foreground virtual app

## Phase 6 — Compatibility hardening
- Matrix-driven fixes against the app corpus in `compat/`
- Logcat-driven iteration with on-device testing by the maintainer

# Compatibility targets: full spectrum, not agent-only

Goal: broad compatibility with Shizuku-based software in general.
Categories, with the surfaces each one exercises:

1. **Protocol checkers / demos** — Shizuku detection, authorization, uid.
2. **Shell terminals** (aShell-class) — `newProcess`, full command set,
   file access, environment variables, exit codes, stderr.
3. **App managers / freezers** (Hail, IceBox-class) — `pm enable/disable/
   suspend`, package visibility, force-stop, AppOps, background control.
4. **Installers** (InstallerX, SAI-class) — silent/downgrade install,
   PackageInstaller sessions, split APKs.
5. **Permission / AppOps managers** — `cmd appops`, permission grant/revoke,
   `dumpsys package/appops`.
6. **File managers / storage tools** — `/sdcard/Android/data|obb`,
   MediaStore, path redirection consistency.
7. **Automation / agents** (Operit-class) — input injection, screenshot,
   UI tree, UserService, virtual display.
8. **Environment / persona tools** (ClaudeWilson-class) — the widest
   surface: SIM/telephony identity, locale, timezone, GPS, build
   fingerprint, Settings global/secure/system, network/VPN/IPv6 visibility,
   proxy hiding, process bodyguard (kill on policy violation),
   multi-user `pm clear`, app hiding (HMA-style presets), cache/data
   inspection of target apps. These tools assume they can reconfigure the
   *environment* of a target app and verify it took effect; in PixelBox
   that maps naturally onto the privacy branch's per-app fingerprint,
   settings spoofing, network scope and app-list hiding — VirtualShizuku
   must expose those through Shizuku/ADB semantics, gated by policy.

## Version floor decision

The runtime floor is **API 23 (Android 6)**, matching the lowest Android
version Shizuku-based apps target; the VirtualShizuku module is gated to
API 23+ at runtime. The primary test device is an Honor V10 on Android 10
(API 29), with 11+ semantics as the design center and 10-specific
fallbacks where they differ. Emulator CI covers API 23/29/33/34. Note
ClaudeWilson-class tools target Android 13-17; their newer-API paths cannot
be validated on the V10 and need a second device or CI emulator for that
range.

# VirtualShizuku

[中文版](README.zh-CN.md)

**VirtualShizuku** is a BlackBox-based Android virtual app container with a
built-in Shizuku-compatible layer. It runs apps inside isolated virtual
processes without root and provides those apps with a policy-gated,
audited virtual shell, Shizuku Binder delivery, and cross-app automation
capabilities.

- Source: <https://github.com/UtopiaGalaxy/VirtualShizuku>
- Application ID: `io.lq.vshizuku`
- Display name: `VShizuku`
- Main test device target: Android 10; the core supports Android 5.0+ and
  VirtualShizuku requires Android 6.0+.

## Features

- **Virtual app container**: install and run multiple apps in separate
  virtual processes/spaces without root.
- **Pixel-style launcher**: home screen, app drawer, dock, wallpaper, app
  icons, space badges, and a sortable home grid. Long-press menu items let
  you add/remove apps, uninstall apps, and enter icon sorting mode.
- **VirtualShizuku**: a container-internal Shizuku-compatible service. Apps
  that expect Shizuku (`shell` uid Binder access) receive a policy-checked,
  audited implementation with `pm`/`am`/`settings`/`appops`/`dumpsys`/`cmd`
  commands, `transactRemote` routing, UserService support, and requestor
  permission grants. `ShizukuBinderWrapper` calls are served for package
  manager writes, ActivityManager force-stop/kill/suspend, Window display and
  rotation, Input injection, Clipboard and AppOps writes, sharing state with
  the shell commands.
- **Interactive shell and file transfer**: `newProcess` returns an
  asynchronous interactive process with streaming stdin/stdout/stderr, exit
  codes, environment and working directory, `cd`, pipelines, redirections,
  `&&`/`||`, and long-running tasks. Chunked Binder transactions plus shell
  `push`/`pull`/`sync`/`external-root` move files between the host external
  transfer root and the container in 256 KiB chunks.
- **VirtualShizuku Manager**: view Shizuku-capable apps with their icons and
  authorize or revoke per-app access.
- **Cross-app automation**: each virtual app process registers a debug agent;
  `input`, `screencap`, and `uiautomator dump` support
  `--target <package>` to control a chosen app. The virtual shell is also
  available through shims and UserService.
- **Background keepalive**: the Bcore daemon is enabled by default and the
  `:vshizuku` process runs as a sticky foreground service with a persistent
  "VirtualShizuku容器保活" notification (restarted after reboot/update).
- **Privacy sandbox**: per-app storage/contact scopes, clipboard isolation,
  disguised permissions, device fingerprint, network/ tracker controls, app
  list hiding, intent isolation, duress wipe, and ephemeral sessions. See
  [PRIVACY.md](PRIVACY.md).
- **Device tools**: fake location, GMS/Play support, file/command shims, and
  diagnostic logs.

## Modules

| Module | Purpose |
| --- | --- |
| `app` | PixelBox-style launcher, settings, VirtualShizuku Manager, and Bcore integration |
| `Bcore` | BlackBox virtual engine and system services |
| `injectadb-api` | Pure-Java capability, policy, and container contracts |
| `virtualshizuku` | Virtual Shell command schemas/routing, transactRemote, UserService registry, agent capabilities |
| `virtualshizuku-android` | Shizuku Binder impersonation, delivery, authorization, and `newProcess` |
| `integration-pixelblackbox` | Adapter from BlackBoxCore to the InjectADB container contract |
| `smoke` / `ci` | On-device smoke APK and emulator CI scripts |

Architecture and implementation notes are under `docs/injectadb/`; see
[COMMAND_ROUTING.md](docs/injectadb/COMMAND_ROUTING.md),
[CROSS_APP_AUTOMATION.md](docs/injectadb/CROSS_APP_AUTOMATION.md), and
[BINDER_ROUTING.md](docs/injectadb/BINDER_ROUTING.md).

## Build

Prerequisites:

- Android SDK API 35, build-tools, and NDK `29.0.13846066`
- JDK 17+ for local pure-Java tests (the Gradle APK workflow uses JDK 21)
- Android Studio or a configured `ANDROID_HOME`

```bash
# Pure-Java tests (no Gradle)
bash run-tests.sh

# Compile the Android core modules against android.jar
ANDROID_JAR=/opt/android-sdk/platforms/android-35/android.jar bash compile-android.sh

# Build the APKs
./gradlew assembleDebug assembleRelease
```

The latest CI-built artifacts are published by the GitHub Actions
`Build APKs` workflow; emulator smoke runs cover API 23/29/33/34.

## Usage notes

- Open the launcher, add apps from **All apps** or the app manager, and
  long-press an icon to manage it.
- On the home screen, open the home menu and choose the icon-sorting entry;
  long-press and drag icons to reorder them. The order is stored in
  `blackbox_launcher_v2`.
- Open **Settings → VirtualShizuku Manager** to grant or revoke Shizuku
  access for each app.
- For cross-app automation, first bring the target app up, then use:

  ```bash
  input --target com.example.target tap 540 1200
  screencap --target com.example.target /sdcard/Download/shot.png
  uiautomator dump --target com.example.target /sdcard/Download/ui.xml
  ```

- On aggressive OEM ROMs, allow autostart and disable battery optimization
  for the host app so the container foreground service keeps running.

## Credits and License

VirtualShizuku builds on the BlackBox virtual engine and the Shizuku
protocol design. Original BlackBox credits include ALEX502, VirtualApp /
VirtualAPK, Dobby, xDL, BlackReflection, and FreeReflection.

Copyright 2022 BlackBox. Licensed under the Apache License, Version 2.0;
see [LICENSE](LICENSE).

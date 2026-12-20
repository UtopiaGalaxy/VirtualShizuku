# VirtualShizuku

[English](README.md)

**VirtualShizuku** 是基于 BlackBox 虚拟引擎的 Android 虚拟应用容器，并在容器内部集成了兼容
Shizuku 的服务层。它不需要 Root，即可让虚拟应用在隔离进程中运行，并为这些应用提供受策略
门控、带审计的虚拟 shell、Shizuku Binder 投递与跨应用自动化能力。

- 源码地址：<https://github.com/UtopiaGalaxy/VirtualShizuku>
- 应用 ID：`io.lq.vshizuku`
- 显示名称：`VShizuku`
- 主要测试环境：Android 10；引擎最低支持 Android 5.0，VirtualShizuku 需要 Android 6.0+。

## 主要功能

- **虚拟应用容器**：无需 Root 即可多开应用，每个应用使用独立虚拟进程/空间运行。
- **Pixel 风格桌面**：桌面、应用抽屉、Dock、壁纸、应用图标和空间角标；桌面图标支持
  长按拖动排序。长按应用图标可添加到桌面、从桌面移除、卸载应用或进入图标排序模式。
- **VirtualShizuku**：容器内部的 Shizuku 兼容实现。需要 Shizuku（shell uid 的 Binder 访问）
  的应用会获得受策略检查和审计的虚拟服务，支持 `pm`/`am`/`settings`/`appops`/`dumpsys`/`cmd`
  命令、`transactRemote` 路由、UserService 以及按请求应用授权的权限控制。
  `ShizukuBinderWrapper` 路径已覆盖包管理写操作、ActivityManager 的
  force-stop/kill/suspend、Window 显示与旋转、Input 注入、Clipboard 和 AppOps 写操作，
  并与 shell 命令共用同一份虚拟状态。
- **交互式 Shell 与文件传输**：`newProcess` 返回异步交互式进程，支持流式 stdin/stdout/stderr、
  正确退出码、环境变量与工作目录、`cd`、管道、重定向、`&&`/`||` 和长任务；
  `push`/`pull`/`sync`/`external-root` 与分块 Binder 事务按 256 KiB 分块在外部传输目录和容器之间
  互传文件。
- **VirtualShizuku Manager**：在管理页显示可申请 Shizuku 权限的应用名称与图标，可逐个授权或撤销。
- **跨应用自动化**：每个虚拟应用进程都会注册调试代理；`input`、`screencap`、`uiautomator dump`
  支持 `--target <包名>` 指定目标应用，也支持通过 shim 与 UserService 执行虚拟 shell 命令。
- **后台保活**：Bcore 守护进程默认开启，`:vshizuku` 作为前台服务以粘性方式运行，并显示
  “VirtualShizuku容器保活”常驻通知；支持开机和 App 升级后重新拉起。
- **隐私沙盒**：每应用存储/联系人作用域、剪贴板隔离、权限伪装、设备指纹、网络与追踪域名
  拦截、应用列表隐藏、Intent 隔离、胁迫自毁和临时会话等。详见 [PRIVACY.md](PRIVACY.md)。
- **设备工具**：虚拟定位、GMS/Play 兼容、文件与系统命令 shim、诊断日志等。

## 模块结构

| 模块 | 作用 |
| --- | --- |
| `app` | PixelBox 风格桌面、设置、VirtualShizuku Manager 与 Bcore 集成 |
| `Bcore` | BlackBox 虚拟引擎与系统服务 |
| `injectadb-api` | 纯 Java 的能力、策略与容器契约 |
| `virtualshizuku` | Virtual Shell 命令 Schema/路由、transactRemote、UserService 注册表和 Agent 能力 |
| `virtualshizuku-android` | Shizuku Binder 仿冒、投递、授权和 `newProcess` |
| `integration-pixelblackbox` | BlackBoxCore 到 InjectADB 容器契约的适配器 |
| `smoke` / `ci` | 真机冒烟测试 APK 与模拟器 CI 脚本 |

设计说明在 `docs/injectadb/`，可先看
[COMMAND_ROUTING.md](docs/injectadb/COMMAND_ROUTING.md)、
[CROSS_APP_AUTOMATION.md](docs/injectadb/CROSS_APP_AUTOMATION.md) 和
[BINDER_ROUTING.md](docs/injectadb/BINDER_ROUTING.md)。

## 构建

依赖：

- Android SDK API 35、build-tools 与 NDK `29.0.13846066`
- 本地纯 Java 测试使用 JDK 17+，GitHub Actions 的 APK 构建使用 JDK 21
- Android Studio 或已配置的 `ANDROID_HOME`

```bash
# 纯 Java 单元测试（无需 Gradle）
bash run-tests.sh

# 对 android.jar 编译 Android 核心模块
ANDROID_JAR=/opt/android-sdk/platforms/android-35/android.jar bash compile-android.sh

# 构建 APK
./gradlew assembleDebug assembleRelease
```

最新构建产物由 GitHub Actions 的 `Build APKs` 工作流发布；模拟器冒烟测试覆盖 API 23/29/33/34。

## 使用说明

- 打开桌面后，可从“所有应用”或应用管理器添加应用；长按图标进行管理。
- 打开桌面菜单中的图标排序入口后，长按并拖动图标即可调整顺序，顺序保存在
  `blackbox_launcher_v2` 中。
- 在“设置 → VirtualShizuku 管理”中为应用授权或撤销 Shizuku 权限，列表会显示应用图标。
- 跨应用自动化时，先启动目标应用，再使用：

  ```bash
  input --target com.example.target tap 540 1200
  screencap --target com.example.target /sdcard/Download/shot.png
  uiautomator dump --target com.example.target /sdcard/Download/ui.xml
  ```

- 在 Honor/EMUI 等系统上，建议把宿主 App 加入自启动和电池优化白名单，避免容器前台服务被清理。

## 致谢与许可

VirtualShizuku 基于 BlackBox 虚拟引擎和 Shizuku 协议设计。原 BlackBox 致谢包括 ALEX502、
VirtualApp / VirtualAPK、Dobby、xDL、BlackReflection 与 FreeReflection。

Copyright 2022 BlackBox。基于 Apache License 2.0 许可，详见 [LICENSE](LICENSE)。

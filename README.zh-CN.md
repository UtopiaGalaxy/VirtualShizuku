# BlackBox / PixelBox + VirtualShizuku

[English README](README.md)

BlackBox 是一个 Android 虚拟引擎，可以在不安装 APK 的情况下克隆并运行虚拟应用，支持 Android 5.0 到 14+，覆盖 ARM64、ARMv7 和 x86 架构。发布的 App 品牌为 **PixelBox**（application ID `io.lq.pixelbox`），引擎与 Java 包名保留 BlackBox 名称。

主要特性：

* **虚拟应用克隆**：同一应用多开、多空间。
* **沙盒隔离**：虚拟应用在隔离进程中运行。
* **无需 Root**：完全在用户空间运行。
* **多架构支持**：32 位与 64 位应用。
* **设备信息伪装**：为虚拟应用修改设备指纹。
* **虚拟定位**：伪造 GPS 坐标。
* **隐私增强**：每应用存储/联系人作用域、剪贴板隔离与审计、权限伪装与空数据、传感器开关、每应用设备指纹、麦克风静音、每应用网络阻断/代理/追踪域名拦截、严格应用列表隐藏、跨应用 Intent 隔离、胁迫密码/自毁、临时会话、强制 FLAG_SECURE 防截图、应用锁与伪装。

## VirtualShizuku / InjectADB

VirtualShizuku 是 PixelBox 容器内部的 Shizuku 兼容层：期望 Shizuku（shell uid 的 Binder 访问）的虚拟应用，会在沙盒内得到一个受策略门控、带审计的 Shizuku 服务仿冒实现，无需 Root，也不需要宿主 ADB。

兼容目标是**全量**的 Shizuku 生态软件，而不只是某一类：

* 协议检测/演示类（Shizuku 是否运行、是否授权）
* Shell 终端类（aShell 等）
* 应用管理/冻结类（Hail、IceBox 等）
* 安装器类（InstallerX、SAI 等）
* 权限/AppOps 管理类
* 文件管理/存储类
* 自动化/Agent 类（Operit 等：输入注入、截图、UI 树、UserService）
* 环境/人设类（ClaudeWilson 等：SIM/运营商、语言、时区、GPS、机型指纹、网络与代理隐藏、进程保镖、多用户清理、应用隐身）

### 模块结构

* `injectadb-api`——能力、策略与容器契约（纯 Java）。
* `virtualshizuku`——Virtual Shell（`pm`/`am`/`cmd`/`settings`/`appops`/`dumpsys`/`input` 等命令的解析与路由）、transactRemote 路由器、UserService 注册表、Agent 能力门面（纯 Java，带单元测试）。
* `virtualshizuku-android`——`IShizukuService` 协议仿冒、向虚拟应用 ShizukuProvider 的 Binder 投递、授权流程、经 Virtual Shell 的 `newProcess`。
* `integration-pixelblackbox`——BlackBoxCore 到 InjectADB 容器契约的适配器。
* `smoke` + `ci/`——真机冒烟测试 APK 及其无 Gradle 构建脚本；模拟器 CI 覆盖 API 23/29/33/34。

设计与状态文档在 `docs/injectadb/`。

### 版本与安全模型

* 版本下限为 **API 23（Android 6）**，以 Android 11+ 语义为设计中心，Android 10 为主测真机，10 的差异做 fallback；13+ 路径需要模拟器 CI 或第二台设备验证。
* 虚拟 shell 身份在所有接口处保持一致（uid 2000、`u:r:shell:s0`）。
* 每项特权能力都经过策略检查并记录审计，VirtualShizuku **不能**绕过 PixelBox 的隐私控制（应用列表隐藏、存储作用域、剪贴板隔离、FLAG_SECURE 等）。
* `transactRemote`（BinderWrapper）按目标服务描述符路由到虚拟服务/策略过滤代理，未知描述符直接拒绝，绝不盲目转发给真实系统服务——那会泄露宿主身份并绕过虚拟化。
* 标准版与隐私版是同一代码库的两种策略配置（compat profile 与 privacy profile），不维护两条长期分叉。

### 本地测试

```bash
./run-tests.sh        # 纯 Java 单元测试，只需 JDK 17+
./compile-android.sh  # Android 模块对 android.jar 编译
bash ci/build-smoke-apk.sh  # 构建冒烟 APK（需 Android SDK）
```

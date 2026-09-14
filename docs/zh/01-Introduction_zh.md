# 01 - 简介

## CMP-CORE 是什么

**Compose Multiplatform Core（CMP-CORE）** 是基于 Kotlin Multiplatform（KMP）的 Compose 多平台核心库集合，在 Android、Desktop、iOS（UIKit）之外，增加了对 **OpenHarmony / 鸿蒙（OHOS）** 的官方适配。它提供：

- **Compose 运行时**：`@Composable`、状态、重组、副作用等与 Android/JVM 侧一致的编程模型。
- **UI 与图形**：布局、绘制、输入、文字、图片等能力在鸿蒙上通过 **ArkUI + Skia/OHRender** 落地。
- **平台桥接**：通过 **NAPI** 与 ArkTS/ArkUI 通信，将 Compose 视图嵌入鸿蒙原生页面（如 XComponent、自定义组件等）。

因此，你可以在鸿蒙应用里用 **Kotlin + Compose** 编写 UI 与业务逻辑，与 Android/iOS 共享大量代码，仅对鸿蒙做必要的平台 API 适配。

## 在鸿蒙上做什么

在鸿蒙侧，CMP-CORE 主要完成以下工作：

1. **渲染**  
   - 使用 Skia 进行 2D 绘制，通过 **OHRender** 或 **XComponent** 与 ArkUI 集成。  
   - 支持离屏缓存、图层快照、多实例下的资源隔离与前后台释放。

2. **与 ArkUI 集成**  
   - 提供 **ComposeArkUIViewController**，在 ArkTS 侧获得一个 NAPI 句柄，可嵌入 ArkUI 组件树。  
   - 支持 **ArkUIView** 等自渲染组件，在 Compose 中挂载原生 ArkUI 节点，实现 Compose 与原生混排。

3. **输入与系统能力**  
   - 触摸、键盘、焦点、拖拽、剪贴板、字体与系统字体缩放、震动反馈、安全区/避让区等，均有鸿蒙实现或适配。

4. **多实例与生命周期**  
   - 支持多个 Compose 实例（多页面/多窗口），具备实例级 VSync、前后台、低内存与 Surface 生命周期管理。

## 适用场景

- 已有 **Kotlin/Compose 多平台** 项目，希望增加鸿蒙端，与 Android/iOS 共享 UI 与业务代码。
- 鸿蒙应用内需要 **声明式 UI** 与 **高性能 2D 渲染**，且希望与现有 Compose 技术栈统一。
- 需要在同一页面中 **混排 Compose 与 ArkUI 原生组件**（如地图、视频、系统控件）。

不适用于：

- 纯 ArkTS/声明式开发、不打算引入 Kotlin/Compose 的场景。
- 仅使用 React Native / Flutter 等其它跨端方案、不接入 CMP-CORE 的项目。

## 支持系统

- **OpenHarmony** 及基于其的 **HarmonyOS**（具体版本以仓库 `compose/ui/ui-arkui` 及 SDK 要求为准，常见为 API 12+）。
- **架构**：ohosArm64、ohosX64（模拟器/部分设备）。
- **构建与开发**：需在 **macOS** 上使用 **DevEco Studio** 配套的 OpenHarmony SDK 与 CMake/Ninja 工具链进行 C++/Kotlin Native 编译；发布到 Maven 后，可在 Windows 等环境使用 DevEco 开发鸿蒙应用。

## 与 React Native 鸿蒙文档的对应关系

若你见过「React Native for OpenHarmony」的文档结构，可简单对应理解：

- **框架介绍 / 架构** → 本文（简介）与 [08-Architecture-and-Extension_zh.md](./08-Architecture-and-Extension_zh.md)。
- **环境搭建 / 快速开始** → [02-Environment-Setup_zh.md](./02-Environment-Setup_zh.md)、[03-Quick-Start_zh.md](./03-Quick-Start_zh.md)。
- **构建、脚本、FAQ** → [04-Build-and-Run_zh.md](./04-Build-and-Run_zh.md)、[06-Scripts-and-Tools_zh.md](./06-Scripts-and-Tools_zh.md)、[07-FAQ_zh.md](./07-FAQ_zh.md)。
- **自渲染 / 混合开发** → [05-Self-Rendering-Guide_zh.md](./05-Self-Rendering-Guide_zh.md)。

CMP-CORE 是 **KMP/Compose** 技术栈，API 与构建方式均以本仓库文档为准，不涉及 React/JS 运行时。

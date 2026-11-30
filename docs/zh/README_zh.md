# CMP Core 鸿蒙（OHOS）文档

本目录为 **Compose Multiplatform Core（CMP-CORE）** 在 OpenHarmony / 鸿蒙平台上的开发与使用文档，面向使用 Kotlin 与 Compose 多平台技术栈、并希望在鸿蒙应用中接入 CMP 能力的开发者。

## 文档阅读顺序

建议按以下顺序阅读，便于从零完成环境搭建、构建运行与进阶使用：

| 序号 | 文档 | 说明 |
| --- | --- | --- |
| 01 | [01-Introduction_zh.md](./01-Introduction_zh.md) | CMP-CORE 是什么、在鸿蒙上做什么、适用场景与支持系统 |
| 02 | [02-Environment-Setup_zh.md](./02-Environment-Setup_zh.md) | JDK / Android Studio / DevEco / SDK / Gradle 等环境与版本要求 |
| 03 | [03-Quick-Start_zh.md](./03-Quick-Start_zh.md) | 最小步骤：克隆 → 配置 → 构建 → 跑通 HAP |
| 04 | [04-Build-and-Run_zh.md](./04-Build-and-Run_zh.md) | 中间产物、脚本与 Gradle 职责、架构隔离与清理 |
| 05 | [05-Self-Rendering-Guide_zh.md](./05-Self-Rendering-Guide_zh.md) | ArkTS/Kotlin 侧用法、多实例与混排、自渲染与统一渲染 |
| 06 | [06-Scripts-and-Tools_zh.md](./06-Scripts-and-Tools_zh.md) | build-ohos、Gradle 任务、hilog 等脚本与工具用法 |
| 07 | [07-FAQ_zh.md](./07-FAQ_zh.md) | FAQ 与排障（如 skikobridge、libkn、ABI 清理等） |
| 08 | [08-Architecture-and-Extension_zh.md](./08-Architecture-and-Extension_zh.md) | 进阶：模块与桥接概览、扩展点与工程结构 |

## LTPO 帧率投票

- [CMP 实例业务帧率投票接入指南](../guides/ltpo-business-vote-user-manual.md)
- [CMP LTPO 本次优化：新增票源、按需触摸票与撤票仲裁](../guides/ltpo-demand-optimization-user-manual.md)
- [CMP LTPO：票源、计算与取消、最终仲裁](../guides/ltpo-framework-complete-user-manual.md)
- [LTPO 按需触摸投票实现说明](../design/ltpo-demand-voting-design.md)

## 本项目用途简述

- **CMP-CORE** 是 Compose Multiplatform 的核心运行时与 UI 层在 **Kotlin Multiplatform（KMP）** 下的实现，支持 Android、Desktop、iOS（UIKit）以及 **OpenHarmony / 鸿蒙（OHOS）**。
- 本仓库在鸿蒙侧的适配包括：ArkUI 集成、Skia/OHRender 渲染、NAPI 桥接、多实例与生命周期管理等，供上层业务或宿主应用通过 **ComposeArkUIViewController** 等方式嵌入 Compose UI。
- 文档围绕「在鸿蒙上使用 CMP-CORE」展开，不涉及 React Native 或其他前端框架；若你来自 React 技术栈，可对照「用声明式 UI 接入鸿蒙」的思路理解，但 API 与构建方式以 Kotlin/Compose 为准。

## 与 Sample 工程的联调与验证

- 关联的 **Sample 工程**（如 `ovcompose-sample`）用于对本仓库进行**测试与验证**。
- **基本流程**：在本仓库执行完 Gradle 并发布到 **Maven Local** 后，在 Sample 工程中运行 Sample，即可依赖本地发布的 CMP-CORE 进行验证。
- **OHOS 额外步骤**：鸿蒙侧还需 **compose.har**。该 HAR 由本仓库内的 **composeApp** 鸿蒙工程在 **DevEco Studio** 中构建产出，需**手工**将构建得到的 `compose.har` 替换到 Sample 工程中（如 `harmonyApp/entry/libs/compose.har`），此为当前的手工发布流程。详见 [03-Quick-Start_zh.md](./03-Quick-Start_zh.md) 与 [04-Build-and-Run_zh.md](./04-Build-and-Run_zh.md)。

## 英文版文档

英文版文档位于 **[../en/](../en/)** 目录下，结构与本目录一致（README + 01–08），便于英文读者查阅。

## 相关资源

- 构建与运行以仓库内 **Gradle** 与 **scripts/build-ohos.sh** 为准。
- 鸿蒙应用开发需使用 **DevEco Studio** 与 **OpenHarmony SDK**，详见 [02-Environment-Setup_zh.md](./02-Environment-Setup_zh.md)。
- 进阶架构与模块划分见 [08-Architecture-and-Extension_zh.md](./08-Architecture-and-Extension_zh.md)。

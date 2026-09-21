# 04 - 构建与运行

本文说明 CMP-CORE 在鸿蒙侧的构建产物、主要脚本与 Gradle 任务的职责，以及架构隔离与清理方式。

## 中间产物概览

构建 OHOS 目标时，会涉及以下类型的中间产物（路径与名称以实际仓库为准）：

| 类型 | 说明 | 典型位置/用途 |
| --- | --- | --- |
| **Kotlin Native 编译结果** | ohosArm64 / ohosX64 的 klib、klib 元数据 | `build/` 下各子模块 |
| **C++ 静态库** | CMake 编译的 `lib*.a`（如 compose_arkui_utils、skikobridge） | `compose/ui/ui-arkui/build/cpp/<target>/` 等 |
| **共享库 .so** | 随 HAR/应用打包的 native 库（如 libskikobridge.so） | 由 ui-arkui 模块产出并随 HAR 发布 |
| **Maven 发布物** | 发布到 Maven Local 的 AAR、klib、pom 等 | `~/.m2/repository` |
| **HAR（compose.har）** | 鸿蒙应用侧依赖的 Harmony Archive，提供 ArkTS/NAPI 与 native 能力 | 由本仓库内 **composeApp** 工程在 DevEco 中构建，需**手工**替换到 Sample 等消费方 |

OHOS 构建依赖 **OpenHarmony SDK** 中的 CMake、Ninja 与 `ohos.toolchain.cmake`，在 macOS 上通过 `OHOS_SDK_HOME` 或 `DEVECO_STUDIO_HOME` 解析 SDK 路径。

## 三个「脚本/入口」的职责

文档中常提到的三类入口对应关系如下：

| 入口 | 含义 | 说明 |
| --- | --- | --- |
| **build-ohos.sh** | 一键构建并发布 OHOS 相关产物到本地 Maven | 执行 `downloadAndroidSdk` + `:mpp:publishComposeJbToMavenLocal -Pcompose.platforms=android,ohos,uikit` |
| **Compose 构建** | 指 Gradle 中 Compose/KMP 相关任务的集合 | 通过 `./gradlew :mpp:publishComposeJbToMavenLocal` 等触发，包含所有 Compose 模块的编译与发布 |
| **OHOS 构建** | 特指 OHOS 目标的 Kotlin Native + C++ 编译 | 上述任务在 `-Pcompose.platforms=ohos` 时会编译 ohosArm64/ohosX64 并打包进发布物 |

因此：

- **compose.sh**：在本仓库中未单独提供，可理解为「Compose 全量构建」由 **Gradle 任务** 完成；若要仅构建 Compose 且含 OHOS，使用 `./gradlew :mpp:publishComposeJbToMavenLocal -Pcompose.platforms=ohos` 或通过 `build-ohos.sh` 一并构建。  
- **ohos.sh**：与本仓库中的 **build-ohos.sh** 对应，即「面向 OHOS 的一键脚本」。

## 架构隔离与清理

- **多目标**：构建时通过 `-Pcompose.platforms=android,ohos,uikit` 指定平台，只编译并发布所选平台，避免无关架构产物。  
- **OHOS ABI**：ohosArm64（真机）、ohosX64（模拟器）由 Kotlin Multiplatform 与 CMake 的 `OHOS_ARCH` 区分，产物分别输出到对应目录。  
- **清理**：  
  - 清理 Gradle 构建缓存：`./gradlew clean`。  
  - 清理本地 Maven 中的 Compose 发布：手动删除 `~/.m2/repository` 下对应 group/artifact 的目录。  
  - 仓库根目录提供的 `cleanTempFiles.sh` 可用于清理 IDE 与 Gradle 临时文件（以脚本实际内容为准）。

## 常用 Gradle 参数（OHOS 相关）

| 参数 | 作用 |
| --- | --- |
| `-Pcompose.platforms=ohos` | 仅构建 OHOS 目标（可与 android、uikit 组合） |
| `-Pandroidx.kLogLevel=DEBUG` | 打印 DEBUG 及以上日志 |
| `-Pandroidx.kLogEnabled=false` | 关闭 KLog |
| `-Pandroidx.ohosTraceEnabled=false` | 关闭 OHOS 侧 Trace |
| `ignoreOhosSdkVersionCheck=true`（gradle.properties） | 跳过 OHOS SDK 版本检查（不推荐长期使用） |

更多脚本与任务说明见 [06-Scripts-and-Tools_zh.md](./06-Scripts-and-Tools_zh.md)。

## 与 Sample 工程的联动（compose.har 手工发布）

- **Sample 工程**（如 `ovcompose-sample`）用于对本仓库进行测试/验证：本仓库执行 `./gradlew :mpp:publishComposeJbToMavenLocal` 并发布到 Maven Local 后，在 Sample 中运行鸿蒙应用即可使用本地 CMP-CORE。
- **OHOS 侧额外步骤**：Sample 的鸿蒙应用还依赖 **compose.har**。该 HAR 不能仅靠 Gradle 产出，需要：
  1. 用 **DevEco Studio** 打开本仓库内的 OHOS App 工程：**`compose/ui/ui-arkui/src/ohosArm64Main/cpp/composeApp`**。
  2. 在 DevEco 中执行构建，得到 **compose.har**。
  3. **手工**将构建出的 `compose.har` 复制到 Sample 工程中，例如 **`<Sample>/harmonyApp/entry/libs/compose.har`**，覆盖原有文件。
- 此后在 Sample 中运行/调试鸿蒙应用时，会使用 Maven Local 的 CMP-CORE 与替换后的 compose.har，完成验证。此为当前的手工发布流程。

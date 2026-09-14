# 02 - 环境准备

本文说明在鸿蒙平台上开发与构建 CMP-CORE 所需的环境与版本要求，以表格式列出，便于对照检查。部分工具链的详细安装与配置可参考各官方手册。

## 环境清单概览

| 项目 | 要求 | 说明 |
| --- | --- | --- |
| **JDK** | 17 | 需在 `JAVA_HOME` 中指定，Gradle 与 Kotlin 编译依赖 |
| **Android Studio / IDEA** | 与仓库 `gradle/libs.versions.toml` 中 AGP 兼容的版本 | 用于开发 Kotlin/Compose 与 Android 目标；仅构建 OHOS 时也需 Gradle JVM 配置 |
| **DevEco Studio** | 最新稳定版（推荐） | 鸿蒙应用开发、SDK 管理、真机/模拟器调试 |
| **OpenHarmony SDK** | 与 DevEco 配套的 SDK，含 native / toolchains | 提供 CMake、Ninja、ohos.toolchain.cmake、hilog 等 |
| **Gradle** | 由仓库 wrapper 指定 | 不单独安装亦可，使用 `./gradlew` |
| **macOS** | 构建 OHOS 原生库（C++/Kotlin Native）的主机 | 当前 OHOS 构建脚本依赖 macOS 上的 SDK 路径 |

## JDK

- **版本**：Java 17。  
- **配置**：设置 `JAVA_HOME` 指向 JDK 17 根目录。  
- **IDE**：在 Android Studio / IDEA 的 **Build, Execution, Deployment → Build Tools → Gradle** 中，将 Gradle JVM 选为 JDK 17。

## Android Studio / IDEA

- 用于编辑 Kotlin、Compose 与 Gradle 脚本；若只构建 OHOS 目标，仍需能运行 Gradle 和 Kotlin Multiplatform 插件。  
- 版本需与仓库 `gradle/libs.versions.toml` 中声明的 **AGP**、**Kotlin** 兼容；具体以仓库说明为准。  
- 构建 OHOS 前需先拉取 Android SDK（见下），以便部分共用逻辑与脚本可执行。

## Android SDK（构建脚本依赖）

- **macOS/Linux**：可通过仓库脚本下载：  
  `./jbdeps/android-sdk/downloadAndroidSdk`  
- **Windows**：从 Android Studio 的 SDK Manager 安装，并设置 `ANDROID_SDK_ROOT`。  
- 组件与目录结构需与脚本使用的 SDK 一致，以便 Gradle 与脚本正常执行。

## DevEco Studio 与 OpenHarmony SDK

- **安装**：从官方渠道下载并安装 [DevEco Studio](https://developer.huawei.com/consumer/cn/doc/harmonyos-guides-V5/ide-software-download-V5)，并按 [配置开发环境](https://developer.huawei.com/consumer/cn/doc/harmonyos-guides-V5/ide-environment-config-V5) 完成基础配置。  
- **SDK 路径**（重要）：  
  - CMP-CORE 的 OHOS 原生构建会使用 **OpenHarmony SDK** 下的 `native`（CMake、Ninja、ohos.toolchain.cmake 等）。  
  - 默认会从以下位置查找（macOS）：  
    - 环境变量 `OHOS_SDK_HOME`，或  
    - `DEVECO_STUDIO_HOME` 所指 DevEco 安装目录下的 `Contents/sdk/default/openharmony`（如 `/Applications/DevEco-Studio.app/Contents/sdk/default/openharmony`）。  
  - 若 SDK 不在默认路径，需在 `gradle.properties` 或环境中设置 `OHOS_SDK_HOME=/path/to/openharmony` 或 `DEVECO_STUDIO_HOME=/path/to/DevEco-Studio.app`。  
- **版本校验**：构建时会检查 SDK 版本；若需跳过校验（不推荐），可在 `gradle.properties` 中设置 `ignoreOhosSdkVersionCheck=true`。

## Gradle

- 使用仓库自带的 **Gradle Wrapper**（`./gradlew`）即可，无需单独安装 Gradle。  
- 版本由 `gradle/wrapper/gradle-wrapper.properties` 决定，与仓库保持一致。

## 环境变量汇总（表格式）

| 变量名 | 用途 | 示例（macOS） |
| --- | --- | --- |
| `JAVA_HOME` | JDK 17 根目录 | `/Library/Java/JavaVirtualMachines/jdk-17.jdk/Contents/Home` |
| `OHOS_SDK_HOME` | OpenHarmony SDK 根目录 | `/Applications/DevEco-Studio.app/Contents/sdk/default/openharmony` |
| `DEVECO_STUDIO_HOME` | DevEco 安装目录（可选，用于推导 SDK） | `/Applications/DevEco-Studio.app` |
| `ANDROID_SDK_ROOT` | Android SDK（Windows 或未用脚本时） | 按实际安装路径 |

## 真机与模拟器

- **真机**：通过 DevEco Studio 配置 [使用真机进行调试](https://developer.huawei.com/consumer/cn/doc/harmonyos-guides-V5/ide-run-device-0000001670539800-V5)。  
- **模拟器**：通过 DevEco 配置 [使用模拟器进行调试](https://developer.huawei.com/consumer/cn/doc/harmonyos-guides-V5/ide-run-emulator-0000001582636200-V5)。  
- 使用 **hdc** 时，可将 SDK 的 `toolchains` 目录加入 `PATH`，并视需要配置 `HDC_SERVER_PORT`（详见官方文档）。

完成以上准备后，可继续 [03-Quick-Start_zh.md](./03-Quick-Start_zh.md) 进行克隆、配置与首次构建。

# 06 - 脚本与工具

本文汇总 CMP-CORE 鸿蒙相关的主要脚本与 Gradle 任务用法，便于日常构建、发布与排查。

## build-ohos.sh

- **路径**：仓库根目录 `scripts/build-ohos.sh`。  
- **作用**：  
  1. 执行 `./jbdeps/android-sdk/downloadAndroidSdk`，确保 Android SDK 存在。  
  2. 执行 `./gradlew :mpp:publishComposeJbToMavenLocal -Pcompose.platforms=android,ohos,uikit`，将 Compose 相关库（含 OHOS）发布到本地 Maven。  
- **用法**：  
  ```bash
  ./scripts/build-ohos.sh
  ```  
  需在仓库根目录执行，且需已配置 JDK 17、OHOS SDK（见 [02-Environment-Setup_zh.md](./02-Environment-Setup_zh.md)）。

## Gradle 任务

| 任务 | 说明 |
| --- | --- |
| `:mpp:publishComposeJbToMavenLocal` | 将 Compose 多平台库发布到 Maven Local；可通过 `-Pcompose.platforms=...` 限定平台。 |
| `:mpp:publishComposeJbToMavenLocal -Pcompose.platforms=ohos` | 仅发布 OHOS 相关产物（也可与 android、uikit 组合）。 |
| `./gradlew clean` | 清理当前项目的 Gradle 构建输出。 |

示例（仅 OHOS）：

```bash
./gradlew :mpp:publishComposeJbToMavenLocal -Pcompose.platforms=ohos
```

示例（OHOS + 调试日志）：

```bash
./gradlew :mpp:publishComposeJbToMavenLocal -Pcompose.platforms=ohos -Pandroidx.kLogLevel=DEBUG
```

## 日志与 Trace 相关参数

| 参数 | 作用 |
| --- | --- |
| `-Pandroidx.kLogLevel=DEBUG` | KLog 输出 DEBUG 及以上。 |
| `-Pandroidx.kLogLevel=WARN` | 仅 WARN 及以上。 |
| `-Pandroidx.kLogEnabled=false` 或 `-Pandroidx.kLogLevel=NONE` | 关闭 KLog。 |
| `-Pandroidx.ohosTraceEnabled=false` | 关闭 OHOS 侧 Trace。 |

可在上述 Gradle 命令后追加使用。

## hilog（鸿蒙侧日志）

- CMP-CORE 的 ArkTS/ETS 与 C++ 层会使用鸿蒙 **hilog** 输出日志（如 `compose/ui/ui-arkui/.../ets/compose/logger/ComposeLogger.ets`、CMake 中链接 `hilog-lib`）。  
- 在 DevEco 或设备上查看 hilog：  
  - 使用 **hdc**：如 `hdc shell hilog`，或通过 DevEco 的 Log 窗口。  
  - 过滤 tag/domain 可更快定位 Compose/ArkUI 相关输出。  
- 仓库内没有单独的「hilog 脚本」；若工程中有封装 hilog 的脚本，以该工程说明为准。

## compose.har 的构建与替换（OHOS 手工流程）

- **compose.har** 是鸿蒙应用（含 Sample 工程）依赖的 HAR，提供 ArkTS/NAPI 与 native 能力；本仓库**不**通过 Gradle 直接产出该 HAR。
- **构建方式**：使用 **DevEco Studio** 打开本仓库内的 OHOS App 工程 **`compose/ui/ui-arkui/src/ohosArm64Main/cpp/composeApp`**，在 DevEco 中执行构建，产物目录中会得到 **compose.har**。
- **替换到 Sample**：将上述构建得到的 `compose.har` **手工复制**到 Sample 工程的 `harmonyApp/entry/libs/` 目录下，覆盖已有的 `compose.har`。Sample 运行时会使用该 HAR 与 Maven Local 中的 CMP-CORE 进行测试/验证。
- 总结：Gradle 只负责发布到 Maven Local；compose.har 需在 DevEco 中由 composeApp 工程构建，并手工替换到 Sample，此为当前的手工发布流程。

## 其他脚本

- **cleanTempFiles.sh**（若存在）：用于清理 IDE 与 Gradle 临时文件，可在遇到缓存问题时执行。  
- **regenerate_xcode_project.sh**：位于 `compose/mpp/demo`，用于 iOS 的 Xcode 工程生成，与 OHOS 无关。

遇到构建或运行问题时可结合 [07-FAQ_zh.md](./07-FAQ_zh.md) 排查。

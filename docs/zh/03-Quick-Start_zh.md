# 03 - 快速开始

本文给出「从零到在鸿蒙上跑通 CMP-CORE」的最小步骤：克隆仓库、配置环境、执行构建脚本并得到可供鸿蒙应用使用的产物，最终在 DevEco 中打包运行 HAP。

## 前置条件

- 已完成 [02-Environment-Setup_zh.md](./02-Environment-Setup_zh.md) 中的 JDK 17、Android SDK、DevEco Studio 与 OpenHarmony SDK、环境变量配置。  
- 当前 CMP-CORE 的 OHOS 原生构建仅在 **macOS** 上支持。

## 步骤一：克隆仓库

```bash
git clone <仓库地址>
cd compose_multiplatform_core_doc   # 或实际仓库根目录名
```

## 步骤二：配置环境

1. **确认 JDK 17**  
   ```bash
   java -version   # 应为 17.x
   echo $JAVA_HOME # 指向 JDK 17
   ```

2. **（macOS）下载 Android SDK（若尚未下载）**  
   ```bash
   ./jbdeps/android-sdk/downloadAndroidSdk
   ```

3. **确认 OpenHarmony SDK**  
   - 使用 DevEco 默认安装时，一般无需额外设置。  
   - 若 SDK 不在默认路径，在项目根目录的 `gradle.properties` 中增加（或使用环境变量）：  
     ```properties
     OHOS_SDK_HOME=/path/to/openharmony
     # 或
     DEVECO_STUDIO_HOME=/path/to/DevEco-Studio.app
     ```

## 步骤三：执行构建脚本（发布到本地 Maven）

在仓库根目录执行：

```bash
./scripts/build-ohos.sh
```

该脚本会：

1. 调用 `./jbdeps/android-sdk/downloadAndroidSdk` 确保 Android SDK 存在。  
2. 执行 Gradle 任务，将 Compose 相关库发布到 **本地 Maven**（`~/.m2/repository`），并包含 **android、ohos、uikit** 平台，例如：  
   ```bash
   ./gradlew :mpp:publishComposeJbToMavenLocal -Pcompose.platforms=android,ohos,uikit
   ```

构建成功后，OHOS 所需的 AAR/klib 等会出现在 Maven Local 中，供鸿蒙应用工程依赖。

## 步骤四（可选）：使用 Sample 工程做验证

若有关联的 **Sample 工程**（如 `ovcompose-sample`），可在本仓库发布到 Maven Local 后，在 Sample 中运行鸿蒙应用，从而利用本仓库进行**测试与验证**。

1. **本仓库已发布到 Maven Local**  
   确保已完成步骤三（`./gradlew :mpp:publishComposeJbToMavenLocal` 或 `./scripts/build-ohos.sh`）。

2. **构建 compose.har（OHOS 必做）**  
   - 本仓库 for OHOS 的鸿蒙侧还需 **compose.har**，该 HAR 由仓库内的 **composeApp** 工程在 DevEco 中构建产出。  
   - 用 **DevEco Studio** 打开本仓库中的 OHOS App 工程：  
     **`compose/ui/ui-arkui/src/ohosArm64Main/cpp/composeApp`**  
   - 在 DevEco 中执行构建，得到 **compose.har**（产出位置以 DevEco 构建输出为准，一般为该工程下的 build 产物目录）。

3. **手工替换 Sample 中的 compose.har**  
   - 将上一步得到的 `compose.har` **手工复制**到 Sample 工程中依赖 HAR 的目录，例如：  
     **`<Sample 工程>/harmonyApp/entry/libs/compose.har`**  
   - 覆盖原有文件即可。此为当前的手工发布流程。

4. **在 Sample 中运行**  
   - 打开 Sample 工程（如 `ovcompose-sample`），在 DevEco 或 Gradle 中运行鸿蒙应用（运行/调试 HAP）。  
   - Sample 会从 **Maven Local** 解析本仓库的 Compose 依赖，并使用你替换后的 **compose.har**，从而完成对 CMP-CORE 的验证。

## 步骤五：在鸿蒙应用中依赖并跑通 HAP（通用）

若无 Sample、或自行接入鸿蒙应用时：

1. **依赖本地发布的 CMP-CORE**  
   在鸿蒙工程的依赖配置中添加对 **Maven Local** 的仓库引用，并依赖 CMP-CORE 的 OHOS 产物（如 `compose.ui.ui-arkui`、`compose.runtime.runtime` 等）。具体模块名与版本以仓库 `mpp/build.gradle.kts` 及发布脚本为准。

2. **compose.har**  
   若应用以 HAR 形式依赖 compose（如 `entry/oh-package.json5` 中 `"compose": "file:./libs/compose.har"`），需按「步骤四」在本仓库的 composeApp 中构建出 compose.har，并放入应用的 `libs/` 目录。

3. **在 ArkTS 中接入 Compose**  
   通过 NAPI 加载 native 库并调用 **ComposeArkUIViewController**，将返回的视图句柄嵌入 ArkUI，详见 [05-Self-Rendering-Guide_zh.md](./05-Self-Rendering-Guide_zh.md)。

4. **编译并运行 HAP**  
   在 DevEco 中选择设备或模拟器，构建并安装 HAP。

## 小结

- **克隆** → **配置** → **执行 `./scripts/build-ohos.sh`（或 `./gradlew :mpp:publishComposeJbToMavenLocal`）** → 若用 Sample 验证：**DevEco 打开 composeApp 构建 compose.har → 手工替换到 Sample 的 entry/libs → 在 Sample 中运行**。  
- 若仅验证「CMP-CORE 能成功为 OHOS 构建并发布」，完成到步骤三即可；OHOS 端跑通需额外完成 compose.har 的构建与替换，详见 [04-Build-and-Run_zh.md](./04-Build-and-Run_zh.md)。

# 06 — Scripts and tools

This document summarizes the main scripts and Gradle tasks for CMP-CORE on OHOS.

## build-ohos.sh

- **Path**: Repo root `scripts/build-ohos.sh`.  
- **Purpose**:  
  1. Run `./jbdeps/android-sdk/downloadAndroidSdk` to ensure the Android SDK exists.  
  2. Run `./gradlew :mpp:publishComposeJbToMavenLocal -Pcompose.platforms=android,ohos,uikit` to publish Compose (including OHOS) to Maven Local.  
- **Usage**:  
  ```bash
  ./scripts/build-ohos.sh
  ```  
  Run from the repo root; JDK 17 and OHOS SDK must be configured (see [02-Environment-Setup](./02-Environment-Setup.md)).

## Gradle tasks

| Task | Description |
| --- | --- |
| `:mpp:publishComposeJbToMavenLocal` | Publish Compose multiplatform libs to Maven Local; use `-Pcompose.platforms=...` to limit platforms. |
| `:mpp:publishComposeJbToMavenLocal -Pcompose.platforms=ohos` | Publish only OHOS (or combine with android, uikit). |
| `./gradlew clean` | Clean Gradle build output. |

Example (OHOS only):

```bash
./gradlew :mpp:publishComposeJbToMavenLocal -Pcompose.platforms=ohos
```

Example (OHOS + debug logs):

```bash
./gradlew :mpp:publishComposeJbToMavenLocal -Pcompose.platforms=ohos -Pandroidx.kLogLevel=DEBUG
```

## Log and Trace parameters

| Parameter | Effect |
| --- | --- |
| `-Pandroidx.kLogLevel=DEBUG` | KLog at DEBUG and above. |
| `-Pandroidx.kLogLevel=WARN` | WARN and above only. |
| `-Pandroidx.kLogEnabled=false` or `-Pandroidx.kLogLevel=NONE` | Disable KLog. |
| `-Pandroidx.ohosTraceEnabled=false` | Disable OHOS Trace. |

Append these to the Gradle commands above as needed.

## hilog (OHOS logging)

- CMP-CORE’s ArkTS/ETS and C++ code use **hilog** (e.g. `compose/ui/ui-arkui/.../ets/compose/logger/ComposeLogger.ets`, and linking `hilog-lib` in CMake).  
- To view hilog in DevEco or on device:  
  - **hdc**: e.g. `hdc shell hilog`, or DevEco’s Log window.  
  - Filter by tag/domain to find Compose/ArkUI output.  
- There is no dedicated “hilog script” in the repo; use your project’s script if it provides one.

## Building and replacing compose.har (OHOS manual process)

- **compose.har** is the HAR that OHOS apps (including the Sample) depend on for ArkTS/NAPI and native APIs. This repo does **not** produce it via Gradle.
- **How to build**: Open this repo’s OHOS App project **`compose/ui/ui-arkui/src/ohosArm64Main/cpp/composeApp`** in **DevEco Studio**, then build in DevEco; **compose.har** will appear in the build output.
- **Replace in Sample**: Manually copy the built `compose.har` to the Sample’s `harmonyApp/entry/libs/` directory, overwriting the existing file. The Sample will then use this HAR together with Maven Local CMP-CORE for testing/validation.
- Summary: Gradle only publishes to Maven Local; compose.har is built from the composeApp project in DevEco and manually replaced in the Sample — that’s the current manual release process.

## Other scripts

- **cleanTempFiles.sh** (if present): Cleans IDE and Gradle temp files; use when fighting cache issues.  
- **regenerate_xcode_project.sh**: Under `compose/mpp/demo`, for iOS Xcode project generation; not related to OHOS.

For build or run issues, see [07-FAQ](./07-FAQ.md).

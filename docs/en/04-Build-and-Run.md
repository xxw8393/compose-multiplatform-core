# 04 — Build and run

This document describes CMP-CORE’s OHOS build outputs, the roles of the main script and Gradle tasks, and isolation and clean procedures.

## Build outputs overview

Building the OHOS target produces (paths and names may vary):

| Type | Description | Typical location / use |
| --- | --- | --- |
| **Kotlin Native** | klib and metadata for ohosArm64 / ohosX64 | Under `build/` in each module |
| **C++ static libs** | CMake-built `lib*.a` (e.g. compose_arkui_utils, skikobridge) | `compose/ui/ui-arkui/build/cpp/<target>/` etc. |
| **Shared .so** | Native libs packaged with HAR/app (e.g. libskikobridge.so) | Produced by ui-arkui and shipped with the HAR |
| **Maven artifacts** | AAR, klib, pom published to Maven Local | `~/.m2/repository` |
| **HAR (compose.har)** | Harmony Archive consumed by OHOS apps; provides ArkTS/NAPI and native APIs | Built from this repo’s **composeApp** in DevEco; must be **manually** replaced in the Sample and other consumers |

OHOS build uses CMake, Ninja, and `ohos.toolchain.cmake` from the **OpenHarmony SDK**; on macOS the SDK path is resolved via `OHOS_SDK_HOME` or `DEVECO_STUDIO_HOME`.

## Script / entry points

| Entry | Meaning | Description |
| --- | --- | --- |
| **build-ohos.sh** | One-shot build and publish for OHOS to Maven Local | Runs `downloadAndroidSdk` + `:mpp:publishComposeJbToMavenLocal -Pcompose.platforms=android,ohos,uikit` |
| **Compose build** | The set of Gradle tasks for Compose/KMP | Triggered by `./gradlew :mpp:publishComposeJbToMavenLocal` etc.; builds and publishes all Compose modules |
| **OHOS build** | OHOS-specific Kotlin Native + C++ build | When `-Pcompose.platforms=ohos` is used, compiles ohosArm64/ohosX64 and includes them in the publication |

So:

- **compose.sh**: Not provided in this repo; “full Compose build” is done by **Gradle**. To build Compose including OHOS, use `./gradlew :mpp:publishComposeJbToMavenLocal -Pcompose.platforms=ohos` or `build-ohos.sh`.  
- **ohos.sh**: Corresponds to **build-ohos.sh** in this repo — the one-shot OHOS script.

## Isolation and clean

- **Multi-target**: Use `-Pcompose.platforms=android,ohos,uikit` to build only the chosen platforms.  
- **OHOS ABI**: ohosArm64 (device) and ohosX64 (emulator) are separated by Kotlin Multiplatform and CMake `OHOS_ARCH`; outputs go to the respective directories.  
- **Clean**:  
  - Gradle: `./gradlew clean`.  
  - Maven Local: delete the relevant group/artifact under `~/.m2/repository`.  
  - `cleanTempFiles.sh` at repo root (if present) can clear IDE and Gradle temp files.

## Common Gradle parameters (OHOS)

| Parameter | Effect |
| --- | --- |
| `-Pcompose.platforms=ohos` | Build only OHOS (can combine with android, uikit) |
| `-Pandroidx.kLogLevel=DEBUG` | Log DEBUG and above |
| `-Pandroidx.kLogEnabled=false` | Disable KLog |
| `-Pandroidx.ohosTraceEnabled=false` | Disable OHOS Trace |
| `ignoreOhosSdkVersionCheck=true` (in gradle.properties) | Skip OHOS SDK version check (not recommended) |

More on scripts and tasks: [06-Scripts-and-Tools](./06-Scripts-and-Tools.md).

## Sample project and compose.har (manual release)

- The **Sample project** (e.g. `ovcompose-sample`) is used to test/validate this repo: after running `./gradlew :mpp:publishComposeJbToMavenLocal` and publishing to Maven Local, run the OHOS app from the Sample to use local CMP-CORE.
- **OHOS extra step**: The Sample’s OHOS app also depends on **compose.har**. That HAR is not produced by Gradle alone:
  1. Open this repo’s OHOS App project in **DevEco Studio**: **`compose/ui/ui-arkui/src/ohosArm64Main/cpp/composeApp`**.
  2. Build in DevEco to get **compose.har**.
  3. **Manually** copy the built `compose.har` into the Sample, e.g. **`<Sample>/harmonyApp/entry/libs/compose.har`**, overwriting the existing file.
- When you run/debug the OHOS app from the Sample, it will use Maven Local CMP-CORE and the replaced compose.har. This is the current manual release process.

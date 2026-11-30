# CMP Core for OpenHarmony (OHOS) — Documentation

This directory contains documentation for **Compose Multiplatform Core (CMP-CORE)** on OpenHarmony / HarmonyOS, for developers using the Kotlin and Compose multiplatform stack who want to integrate CMP on OHOS.

## Reading order

Read the documents in the following order to go from zero to environment setup, build, and advanced usage:

| # | Document | Description |
| --- | --- | --- |
| 01 | [01-Introduction.md](./01-Introduction.md) | What CMP-CORE is, what it does on OHOS, use cases, and supported systems |
| 02 | [02-Environment-Setup.md](./02-Environment-Setup.md) | JDK, Android Studio, DevEco, SDK, Gradle requirements |
| 03 | [03-Quick-Start.md](./03-Quick-Start.md) | Minimal path: clone → configure → build → run HAP |
| 04 | [04-Build-and-Run.md](./04-Build-and-Run.md) | Build outputs, script and Gradle roles, isolation and clean |
| 05 | [05-Self-Rendering-Guide.md](./05-Self-Rendering-Guide.md) | ArkTS/Kotlin usage, multi-instance and interop, self vs unified rendering |
| 06 | [06-Scripts-and-Tools.md](./06-Scripts-and-Tools.md) | build-ohos, Gradle tasks, hilog, and tool usage |
| 07 | [07-FAQ.md](./07-FAQ.md) | FAQ and troubleshooting (e.g. skikobridge, libkn, ABI clean) |
| 08 | [08-Architecture-and-Extension.md](./08-Architecture-and-Extension.md) | Advanced: module and bridge overview, extension points |

## LTPO frame-rate voting

- [Business frame-rate votes for a CMP instance](ltpo-business-vote-user-manual.md)
- [CMP LTPO demand-based voting](ltpo-demand-optimization-user-manual.md)
- [CMP LTPO frame-rate voting](ltpo-framework-complete-user-manual.md)
- [Demand-based LTPO touch voting on OHOS](ltpo-demand-voting-design.md)

## What this project is for

- **CMP-CORE** is the Compose multiplatform core runtime and UI layer built on **Kotlin Multiplatform (KMP)**, supporting Android, Desktop, iOS (UIKit), and **OpenHarmony / HarmonyOS (OHOS)**.
- This repository’s OHOS adaptation includes ArkUI integration, Skia/OHRender rendering, NAPI bridging, multi-instance and lifecycle handling, so host apps can embed Compose UI via **ComposeArkUIViewController** and related APIs.
- The docs focus on “using CMP-CORE on OHOS” and do not cover React Native or other UI frameworks; APIs and build steps follow Kotlin/Compose.

## Sample project integration and validation

- The associated **Sample project** (e.g. `ovcompose-sample`) is used to **test and validate** this repository.
- **Basic flow**: After running Gradle in this repo and publishing to **Maven Local**, run the Sample app in the Sample project to use the locally published CMP-CORE.
- **OHOS extra step**: The OHOS app also needs **compose.har**. That HAR is produced by building the **composeApp** OHOS project inside this repo in **DevEco Studio**; you must **manually** replace `compose.har` in the Sample project (e.g. `harmonyApp/entry/libs/compose.har`). This is the current manual release process. See [03-Quick-Start](./03-Quick-Start.md) and [04-Build-and-Run](./04-Build-and-Run.md).

## Chinese version

The Chinese documentation is in **[../zh/](../zh/)** (README_zh.md + 01-Introduction_zh.md … 08-Architecture-and-Extension_zh.md).

## References

- Build and run follow this repo’s **Gradle** and **scripts/build-ohos.sh**.
- OHOS app development requires **DevEco Studio** and **OpenHarmony SDK**; see [02-Environment-Setup](./02-Environment-Setup.md).
- Architecture and modules: [08-Architecture-and-Extension](./08-Architecture-and-Extension.md).

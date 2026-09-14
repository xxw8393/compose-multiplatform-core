# 01 — Introduction

## What is CMP-CORE

**Compose Multiplatform Core (CMP-CORE)** is a set of Compose multiplatform core libraries on **Kotlin Multiplatform (KMP)**, with official support for **OpenHarmony / HarmonyOS (OHOS)** in addition to Android, Desktop, and iOS (UIKit). It provides:

- **Compose runtime**: `@Composable`, state, recomposition, side effects — the same programming model as on Android/JVM.
- **UI and graphics**: Layout, drawing, input, text, images on OHOS via **ArkUI + Skia/OHRender**.
- **Platform bridge**: Communication with ArkTS/ArkUI via **NAPI**, embedding Compose views into native OHOS pages (e.g. XComponent, custom components).

You can write UI and business logic in **Kotlin + Compose** in an OHOS app, share most code with Android/iOS, and only adapt platform APIs where needed.

## What it does on OHOS

On OHOS, CMP-CORE mainly:

1. **Rendering**  
   - 2D drawing with Skia, integrated with ArkUI via **OHRender** or **XComponent**.  
   - Offscreen caching, layer snapshots, per-instance resource isolation and release when in background.

2. **ArkUI integration**  
   - **ComposeArkUIViewController** gives an NAPI handle on the ArkTS side that can be embedded in the ArkUI tree.  
   - **ArkUIView** and similar components let you mount native ArkUI nodes inside Compose for mixed Compose/native UIs.

3. **Input and system capabilities**  
   - Touch, keyboard, focus, drag-and-drop, clipboard, fonts and system font scale, haptics, safe areas — all have OHOS implementations or adaptations.

4. **Multi-instance and lifecycle**  
   - Multiple Compose instances (multi-page / multi-window) with per-instance VSync, foreground/background, low-memory and Surface lifecycle handling.

## Use cases

- You have a **Kotlin/Compose multiplatform** project and want to add OHOS while sharing UI and business code with Android/iOS.
- Your OHOS app needs **declarative UI** and **high-performance 2D rendering** and you want to stay on the Compose stack.
- You need **mixed Compose and native ArkUI** on the same screen (e.g. map, video, system controls).

Not suitable for:

- Pure ArkTS/declarative development without Kotlin/Compose.
- Projects using only React Native, Flutter, or other stacks that do not integrate CMP-CORE.

## Supported systems

- **OpenHarmony** and **HarmonyOS** based on it (exact version per repo `compose/ui/ui-arkui` and SDK; typically API 12+).
- **Architectures**: ohosArm64, ohosX64 (emulator / some devices).
- **Build**: C++/Kotlin Native for OHOS is built on **macOS** using the OpenHarmony SDK and CMake/Ninja from DevEco Studio. After publishing to Maven, you can use DevEco on Windows etc. to develop OHOS apps.

## Mapping from React Native for OpenHarmony docs

If you are familiar with the “React Native for OpenHarmony” doc structure:

- **Framework intro / architecture** → This doc and [08-Architecture-and-Extension](./08-Architecture-and-Extension.md).
- **Environment / quick start** → [02-Environment-Setup](./02-Environment-Setup.md), [03-Quick-Start](./03-Quick-Start.md).
- **Build, scripts, FAQ** → [04-Build-and-Run](./04-Build-and-Run.md), [06-Scripts-and-Tools](./06-Scripts-and-Tools.md), [07-FAQ](./07-FAQ.md).
- **Self-rendering / hybrid** → [05-Self-Rendering-Guide](./05-Self-Rendering-Guide.md).

CMP-CORE is the **KMP/Compose** stack; APIs and build steps are as described in this repo’s docs and do not involve React/JS runtimes.

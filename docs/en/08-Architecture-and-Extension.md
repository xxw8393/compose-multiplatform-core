# 08 — Architecture and extension

This document is an advanced overview of CMP-CORE’s OHOS module layout and bridge architecture for extension and customization. Details follow the repo’s code and structure.

## Module overview

OHOS-related code is spread across (paths and names as in the repo):

| Module / area | Responsibility |
| --- | --- |
| **compose/ui/ui** | Compose UI and ohos platform: ComposeArkUIViewContainer, ComposeArkUIViewController, input, drag, fonts, resources, Insets, clipboard, etc. |
| **compose/ui/ui-arkui** | ArkUI adapter and C++: NAPI bridge, CMake build, skikobridge, EGL/Skia, hilog, ArkTS Compose.ets, etc. |
| **compose/export** | Public API: ArkUIViewController, createControllerNapiValue, etc., for host apps to integrate via NAPI. |
| **compose/foundation** | Layout, WindowInsets, and other foundation ohos implementations. |
| **compose/material3** | Material3 on OHOS (e.g. window size, navigation). |
| **lifecycle / navigation / savedstate** | KMP multiplatform lifecycle, navigation, SavedState with ohos support. |
| **mpp** | Publish config: platform list and Maven publish tasks for Compose components (including OHOS). |

## Bridge and rendering pipeline

- **Kotlin → NAPI → C++ → ArkUI**  
  - Kotlin uses **kotlinx-cinterop** etc. with NAPI and exposes the Compose controller as `napi_value`.  
  - C++ (skikobridge, compose_arkui_utils, etc.) handles NAPI registration, events, and dispatch, and calls ArkUI/EGL/Skia.  
  - ArkTS loads the so, calls NAPI to get the view handle, then attaches it to XComponent or a custom component.

- **Rendering**  
  - **OHRender**: When there is no XComponent, VSync comes from the ArkTS RenderNode; it does not rely on Choreographer heartbeat.  
  - **XComponent**: Traditional path driven by platform VSync; each instance has its own Surface and EGL Context; onHideCleanup / onSurfaceShow on foreground/background.

- **Multi-instance**  
  - Each ComposeArkUIViewContainer has its own VSync, offscreen cache, DMA release, and font/config isolation; PrefetchScheduler and resource release are multi-instance aware.

## Extension points (conceptual)

- **Platform capabilities**: Fonts, clipboard, safe area, input, drag, etc. are provided via `expect/actual` or OHOS-specific code; add new ones by following existing ohos implementations under platform.  
- **Self-rendering**: Mount native nodes via **ArkUIView**, **ForeArkUIView**, **TouchableArkUIView**; when adding new ArkUI components, agree on name/parameter/update on both ArkTS and Kotlin.  
- **Build**: OHOS target and CMake are wired in `compose/ui/ui-arkui/build.gradle.kts`; register and link new C++ libs or CMake subdirs there.

## References

- **architecture / engineering**: If your org has separate architecture or engineering docs (e.g. directory naming, dependency boundaries), follow and reference them when extending.  
- **MULTIPLATFORM.md**: At the repo root; general multiplatform notes, Gradle params, test and publish flow.

This doc is an overview only; for concrete APIs, class names, and build config, see the repo source.

# 05 — Self-rendering guide

This document explains how to use CMP-CORE’s Compose capabilities in an OHOS app: ArkTS and Kotlin integration, multi-instance and interop notes, and the difference between “self-rendering” and “unified rendering”.

## ArkTS side: embedding Compose views

In an OHOS ArkTS page you use **NAPI** to access CMP-CORE’s native layer:

1. **Load native libs**  
   In ETS, load the so that includes SkikoBridge and the Compose bridge (e.g. `import 'libskikobridge.so'` or via project native deps), and ensure initialization completes before calling NAPI.

2. **Get the Compose controller handle**  
   Call the API exposed by the Kotlin/NAPI layer with `napi_env` and the Composable content (defined on the Kotlin side) to obtain an `napi_value` representing **ComposeArkUIViewController**. That handle is the “Compose root view” you can embed in ArkUI.

3. **Embed in ArkUI**  
   Attach the handle to an XComponent, custom component, or other ArkUI container so the page shows the Compose-rendered content. Exact APIs are in the repo under `compose/export`, `compose/ui/ui-arkui`, and the ETS wrappers.

## Kotlin side: Composable and controller config

- **ComposeArkUIViewController**  
  - Create from Kotlin with `ComposeArkUIViewController(env, content = { ... })` or the overload that takes `configure: ComposeArkUIViewControllerConfiguration.() -> Unit`.  
  - Use `configure` for controller-level behavior (lifecycle, back key, multi-instance, etc.).  
  - The returned `napi_value` is passed to the ArkTS side for mounting.

- **Content**  
  - `content` is `@Composable () -> Unit`, same as on Android/JVM; you can use any Compose UI (layout, Material, custom).  
  - Platform capabilities (context, resources, fonts, safe area, etc.) are provided via `CompositionLocalProvider` inside `ComposeArkUIViewContainer`; you don’t need to obtain them again in app code.

## Multi-instance and interop

- **Multi-instance**  
  - CMP-CORE supports multiple **ComposeArkUIViewContainer** instances in one process (multi-page / multi-window).  
  - Each has its own lifecycle, VSync, offscreen cache and resource release; foreground/background triggers onHide/onSurfaceShow etc. so background instances don’t hold GPU/memory.  
  - For debugging “who holds VSync” in the background, see repo logs and options around FrameMetricsCollector and long background duration.

- **Interop**  
  - **ArkUIView**, **ForeArkUIView**, **TouchableArkUIView** mount “native ArkUI nodes” in the Compose tree.  
  - **Back**: Below the Compose layer; layout and touch handled by ArkUI.  
  - **Fore**: Above the Compose layer; good for overlays and floating UI.  
  - **Touchable**: Participates in touch on the ArkUI side, bypassing Compose gesture chain; good for map, video, etc.  
  - Keep **TouchableArkUIView** higher in the Compose tree to avoid touch conflicts.

## Self-rendering vs unified rendering

- **Unified rendering (OHRender / XComponent)**  
  - The whole Compose UI is drawn by Skia on one Surface and connected to ArkUI via XComponent or OHRender’s RenderNode; VSync can come from the platform or Choreographer.  
  - Best for “full-page Compose” or Compose with a small amount of native content.

- **Self-rendering (ArkUIView etc.)**  
  - Some nodes are rendered by native ArkUI (e.g. Text, Image, Video) with Compose doing layout and composition, or you embed custom ArkUI via **ArkUIView**.  
  - Best when you need native controls or tight integration with system UI.

You can mix both: unified rendering for the main content and **ArkUIView** for specific native nodes. Choice depends on performance, compatibility, and product needs.

## Code references

- Controller and container: `compose/ui/ui/src/ohosArm64Main/.../ComposeArkUIViewController.kt`, `ComposeArkUIViewContainer.kt`.  
- ArkTS entry and so loading: `compose/ui/ui-arkui/.../ets/compose/Compose.ets` etc.  
- ArkUIView interop: `compose/ui/ui/src/ohosArm64Main/.../interop/ArkUIView.ohos.kt`.  
- More on architecture: [08-Architecture-and-Extension](./08-Architecture-and-Extension.md).

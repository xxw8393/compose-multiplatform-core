# 05 - 自渲染使用指南

本文介绍在鸿蒙应用中如何使用 CMP-CORE 的 Compose 能力：ArkTS 与 Kotlin 侧的接入方式、多实例与混排注意点，以及「自渲染」与「统一渲染」的区别。

## ArkTS 侧：接入 Compose 视图

在鸿蒙 ArkTS 页面中，需要通过 **NAPI** 使用 CMP-CORE 提供的 native 能力：

1. **加载 native 库**  
   在 ETS 中加载包含 SkikoBridge 与 Compose 桥接的 so（如通过 `import 'libskikobridge.so'` 或工程配置的 native 依赖），确保在调用 NAPI 前完成初始化。

2. **获取 Compose 控制器句柄**  
   调用 Kotlin/NAPI 层暴露的接口，传入 `napi_env` 与 Composable 内容（由 Kotlin 侧定义），得到表示 **ComposeArkUIViewController** 的 `napi_value`。该句柄对应一个可嵌入 ArkUI 的「Compose 根视图」。

3. **嵌入 ArkUI**  
   将得到的视图句柄挂到 XComponent、自定义组件或 ArkUI 的某个容器节点上，即可在鸿蒙页面中显示 Compose 渲染的内容。具体 API 以仓库中 `compose/export`、`compose/ui/ui-arkui` 及 ETS 封装为准。

## Kotlin 侧：Composable 与控制器配置

- **ComposeArkUIViewController**  
  - 在 Kotlin 中通过 `ComposeArkUIViewController(env, content = { ... })` 或带 `configure: ComposeArkUIViewControllerConfiguration.() -> Unit` 的重载创建。  
  - `configure` 可用于设置控制器级别的行为（如与生命周期、返回键、多实例相关的配置）。  
  - 返回的 `napi_value` 交给 ArkTS 侧挂载。

- **内容**  
  - `content` 为 `@Composable () -> Unit`，与 Android/JVM 侧一致，可写任意 Compose 组件（布局、Material、自定义等）。  
  - 平台能力（上下文、资源、字体、安全区等）通过 `ComposeArkUIViewContainer` 内部的 `CompositionLocalProvider` 注入，无需在业务层重复获取。

## 多实例与混排

- **多实例**  
  - CMP-CORE 支持同一进程中多个 **ComposeArkUIViewContainer** 实例（多页面/多窗口）。  
  - 每个实例有独立的生命周期、VSync、离屏缓存与资源释放；前后台切换时会触发 onHide/onSurfaceShow 等，避免后台实例占用过多 GPU/内存。  
  - 若需在 Debug 下排查「谁在持有 VSync」等问题，可参考仓库中与 FrameMetricsCollector、长时间后台相关的日志与开关。

- **混排**  
  - **ArkUIView**、**ForeArkUIView**、**TouchableArkUIView** 等用于在 Compose 树中挂载「原生 ArkUI 节点」。  
  - **Back**：在 Compose 层之下，由 ArkUI 负责布局与触摸。  
  - **Fore**：在 Compose 层之上，适合弹层、悬浮。  
  - **Touchable**：在 ArkUI 侧参与触摸测试，不经过 Compose 手势链，适合地图、视频等需要原生手势的组件。  
  - 使用混排时注意层级顺序与触摸冲突，文档建议将 **TouchableArkUIView** 放在 Compose 树靠上位置以避免事件冲突。

## 自渲染 vs 统一渲染

- **统一渲染（OHRender / XComponent）**  
  - Compose 整体在一个 Surface 上由 Skia 绘制，通过 XComponent 或 OHRender 的 RenderNode 与 ArkUI 对接，VSync 可由平台或 Choreographer 驱动。  
  - 适合「整页 Compose」或 Compose 为主、少量原生的场景。

- **自渲染（ArkUIView 等）**  
  - 部分节点由 ArkUI 原生组件渲染（如 Text、Image、Video），Compose 只负责布局与组合；或通过 **ArkUIView** 嵌入自定义 ArkUI 组件。  
  - 适合需要原生控件能力、或与系统 UI 深度结合的混排场景。

两者可在同一应用中并存：主内容用统一渲染，局部用 **ArkUIView** 挂载原生节点。具体选择取决于性能、兼容性与产品需求。

## 参考代码位置（便于查阅）

- 控制器与容器：`compose/ui/ui/src/ohosArm64Main/.../ComposeArkUIViewController.kt`、`ComposeArkUIViewContainer.kt`。  
- ArkTS 入口与 so 加载：`compose/ui/ui-arkui/.../ets/compose/Compose.ets` 等。  
- ArkUIView 混排：`compose/ui/ui/src/ohosArm64Main/.../interop/ArkUIView.ohos.kt`。  
- 更多架构说明见 [08-Architecture-and-Extension_zh.md](./08-Architecture-and-Extension_zh.md)。

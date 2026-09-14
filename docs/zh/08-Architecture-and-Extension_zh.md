# 08 - 架构与扩展

本文为进阶内容，概览 CMP-CORE 在鸿蒙侧的模块划分与桥接架构，便于扩展与二次开发；详细实现以仓库内代码与工程结构为准。

## 模块概览

鸿蒙相关能力主要分布在以下模块（路径与命名以仓库为准）：

| 模块/区域 | 职责 |
| --- | --- |
| **compose/ui/ui** | Compose 通用 UI 与 ohos 平台实现：ComposeArkUIViewContainer、ComposeArkUIViewController、输入、拖拽、字体、资源、Insets、剪贴板等。 |
| **compose/ui/ui-arkui** | ArkUI 适配与 C++ 层：NAPI 桥接、CMake 构建、skikobridge、EGL/Skia、hilog、ArkTS 侧 Compose.ets 等。 |
| **compose/export** | 对外导出：ArkUIViewController、createControllerNapiValue 等，供宿主应用通过 NAPI 接入。 |
| **compose/foundation** | 布局、WindowInsets 等 foundation 的 ohos 实现。 |
| **compose/material3** | Material3 在鸿蒙上的适配（如窗口尺寸、导航等）。 |
| **lifecycle / navigation / savedstate** | 生命周期、导航、SavedState 的 KMP 多平台实现，其中包含 ohos 支持。 |
| **mpp** | 发布配置：Compose 各组件的平台列表与 Maven 发布任务（含 OHOS）。 |

## 桥接与渲染链路

- **Kotlin → NAPI → C++ → ArkUI**  
  - Kotlin 侧通过 **kotlinx-cinterop** 等与 NAPI 交互，将 Compose 控制器暴露为 `napi_value`。  
  - C++ 层（skikobridge、compose_arkui_utils 等）负责 NAPI 模块注册、事件与调度，并调用 ArkUI/EGL/Skia 等。  
  - ArkTS 侧加载 so、调用 NAPI 获取视图句柄，再挂到 XComponent 或自定义组件。

- **渲染**  
  - **OHRender**：无 XComponent 时，VSync 由 ArkTS RenderNode 驱动，不依赖 Choreographer 的心跳。  
  - **XComponent**：传统路径，由平台 VSync 驱动；多实例下各有独立 Surface 与 EGL Context，前后台切换时有 onHideCleanup / onSurfaceShow 等。

- **多实例**  
  - 各 ComposeArkUIViewContainer 拥有独立 VSync、离屏缓存、DMA 释放与字体/配置隔离；PrefetchScheduler、资源释放等已做多实例适配。

## 扩展点（概念）

- **平台能力**：字体、剪贴板、安全区、输入、拖拽等通过 `expect/actual` 或 OHOS 专用实现提供，新增能力时可仿照现有 platform 下的 ohos 实现。  
- **自渲染**：通过 **ArkUIView**、**ForeArkUIView**、**TouchableArkUIView** 等挂载原生节点；扩展新的 ArkUI 组件时需在 ArkTS 与 Kotlin 两侧约定 name/parameter/update。  
- **构建**：OHOS 目标与 CMake 集成在 `compose/ui/ui-arkui/build.gradle.kts` 中，新增 C++ 库或 CMake 子目录时需在该处注册并链接。

## 工程与参考

- **architecture / engineering**：若仓库或组织内有单独的架构文档、工程规范（如目录命名、依赖边界），扩展时应一并遵循并引用。  
- **MULTIPLATFORM.md**：仓库根目录的 MULTIPLATFORM.md 包含通用多平台说明、Gradle 参数、测试与发布流程，可作为补充。

本文仅做概览；具体 API、类名与构建配置以仓库源码为准。

# Skia 路线「DVSync」文档索引

本仓库历史上在 **`统一渲染DVSync方案.md`** 中用 **DVSync** 指代 **Fusion 路径下的 LazyColumn + ArkUI Scroll 穿刺（Decoupled 语义）**，与 **OpenHarmony `native_vsync.h` 中的 `OH_NativeVSync_DVSyncSwitch`** 不是同一概念。

请按需阅读：

| 文档 | 说明 |
|------|------|
| [**engineering/DVSync-OHNativeVSync-Skia方案.md**](engineering/DVSync-OHNativeVSync-Skia方案.md) | **Skia 自渲染 + 系统 Native DVSync 开关**：术语对照、系统语义、**H1～H5 待验证假设**、**XComponent 与临时 `OH_NativeVSync` 代码锚点**、句柄策略 A/B/C、**fling 状态机**、与 **LTPO / FrameController** 协调、Fusion 隔离、分阶段路线、**风险登记**、**验收标准**、**决策记录表**（**新图 / 新 API 以本文为准**）。 |
| [**统一渲染DVSync方案.md**](../统一渲染DVSync方案.md) | **Fusion / 统一渲染** 穿刺；Skia 禁止照搬 patch，可作语义与验收对照。 |
| [**LazyColumn-DVSync-second-native-fling-investigation.md**](LazyColumn-DVSync-second-native-fling-investigation.md) | LazyColumn + 二次 native fling 等调研记录（与 Fusion 穿刺相关）。 |

后续若将 Native-DVSync 合入主线，建议在本索引中追加 **实际 API 类名、默认开关策略与版本矩阵**（能力下限与 capi 一致：**Harmony API ≥ 14**；符号见 [`docs/engineering/capi-native-vsync-h.md`](engineering/capi-native-vsync-h.md)）。**当前 Skia 策略摘要**：`OhosNativeDvsync` 仅在 **`MutatePriority.Default`** 且 **`ScrollGesturePerformanceHook.BLOCK_KIND_VELOCITY_FLING`**（`doFlingAnimation` 经协程上下文标注）时开启；拖动（`UserInput`）、`semanticsScrollBy`、`animateScrollBy` 等 **不** 开启；详见 [`engineering/DVSync-OHNativeVSync-Skia方案.md`](engineering/DVSync-OHNativeVSync-Skia方案.md) §6.2.1。

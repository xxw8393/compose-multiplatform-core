# CMP for OpenHarmony Developer Test Architecture

本文描述 CMP for OpenHarmony 当前开发者测试架构。它面向需要理解整体设计、扩展新模块测试、接入 CI gate 的开发者。

## 背景

CMP for OpenHarmony 与普通 JVM / Android 测试环境不同。Compose Core 中一部分逻辑可以在 Kotlin/Native 层直接验证，但 `compose:ui:ui`、`ui-arkui`、`ComposeArkUIViewController` 等能力必须依赖 OpenHarmony 的真实运行时：

- HAP 包装与安装。
- Ability 生命周期。
- ArkTS 页面与组件树。
- NAPI 模块加载。
- Kotlin/Native shared library `libkn.so`。
- `ArkUIView` create / update / dispose 生命周期。
- UI 线程、窗口和平台事件循环。

因此测试架构不能只依赖单一 `test.kexe`。当前架构采用按运行时依赖拆分的 gate：纯逻辑尽量放在 KN build gate，或 HAP/Hypium runtime gate 中的 computation-runtime tests；平台相关能力放入 HAP 测试壳自动运行。

## 设计目标

测试架构遵循以下目标：

- **分层明确**：纯逻辑、应用内 Compose UI 基础 API、HAP 真实渲染视觉用例分别进入不同测试类型。
- **CI 可自动化**：不依赖人工点按、肉眼判断或设备截图。
- **开发者低成本扩展**：新增 rendering visual test 只声明元信息和测试内容，不关心页面布局。
- **结果可机器解析**：Python gate 只看稳定 marker、Hypium 退出结果和失败日志。
- **适配 HAP 运行约束**：依赖 ArkUI 的测试必须在 HAP 壳内运行。
- **渐进接入模块**：已打通的模块先进入 gate，暂未打通的模块可以按依赖类型逐步迁移。

## 总体架构

```mermaid
flowchart TD
    Dev["Developer / CI"] --> Gate["busytown/ohos/ohos_compose_tests.sh"]

    Gate --> KnGate["KN build gate"]
    Gate --> HapGate["HAP/Hypium runtime gate"]

    KnGate --> Kexe["linkDebugTestOhosArm64"]
    Kexe --> NativeBinary["out/.../debugTest/test.kexe"]

    HapGate --> BuildHap["build_test_hap.sh"]
    BuildHap --> CoreKlib["compile selected OHOS klibs"]
    CoreKlib --> LauncherSo["link ohos-test-launcher libkn.so"]
    LauncherSo --> Hap["main HAP + ohosTest HAP"]
    Hap --> Device["OpenHarmony Device"]

    Device --> Hypium["Hypium aa test"]
    Hypium --> ApiTests["Computation-runtime tests"]

    Device --> InApp["Python/Hypium aa start per rendering visual test"]
    InApp --> UiApiTests["Compose UI foundation API tests"]
    InApp --> VisualTests["HAP real rendering visual tests"]

    VisualTests --> Marker["VISUAL_CASE_DONE + PNG golden diff"]
    Marker --> GateResult["CI pass / fail"]
```

## 关键组件

### `busytown/ohos/ohos_compose_tests.sh` / `busytown/ohos/ohos_compose_tests.py`

顶层 CI gate 由 shell wrapper 和 Python 实现组成。`busytown/ohos/ohos_compose_tests.sh` 只负责定位脚本目录并转发参数；`busytown/ohos/ohos_compose_tests.py` 负责核心逻辑：

- 解析 `--gate`、`--mode`、`--modules`、`--device`、`--renderer-backend`、`--kn-modules`、`--golden-dir`、`--gradle-arg` 等。
- 构建 KN build gate 的 `test.kexe`。
- 调用 HAP/Hypium runtime gate 的 HAP 构建脚本。
- 安装 HAP。
- 执行 Hypium。
- 按 rendering visual test index 拉起 In-App 测试页。
- 校验运行时 backend 身份与 `--renderer-backend` 一致。
- 轮询 hilog 并解析 rendering visual test marker。
- 对需要输入的 case 自动注入点击并断言输入 marker。
- 通过 Hypium Python `UiDriver` 统一完成设备安装、唤醒、点击、hilog 读取和文件拉取；截图采集使用无损 PNG backend。公共目录 golden 由 Skia Renderer 和 Fusion Renderer 共同逐像素比对，backend 子目录 golden 只由对应渲染管线比对。

日志隔离说明：KN 门禁按本次进程 PID 读取 `Konan_main` hilog，visual 门禁按本次应用 PID 加唯一 runId 读取 hilog，两者都不会清空设备全局日志（不调用 `hilog -r`）。

hilog 读取方式（小白版）：设备上只跑一条最简的、非阻塞、按 PID 隔离的查询 `hilog -x -P <PID>`，不再带尾部行数参数，也不在设备里 `grep`/`tail`/管道，更不清空全局日志。“最后 N 行”的裁剪在 Python 主机内存里做，再交给上层按 runId 切片判结果。原因是不同 HarmonyOS 版本的 hilog 参数组合兼容性不同（有的版本拒绝 `-x` 和 `-z` 一起用，会返回参数不兼容错误，导致视觉 runner 收不到 `VISUAL_CASES_START` 而超时）。把“取哪段日志”放在主机上、设备只负责兼容地查，代码跨版本更稳。

关键通过条件：

```text
TestFinished-ResultCode: 0
Failure: 0
Error: 0
VISUAL_CASE_DONE id=<case-id> index=<i> passed=1 failed=0 catalogTotal=N
```

KN 独立测试同时识别 Kotlin/Native 的 `finished` 汇总和 `GoogleTest` 最终汇总。遇到失败时，报告首页必须同时给出失败用例名和首个根因异常，不能只写笼统的“执行失败”；完整可读上下文保存在 `failures.txt`。

### marker 顺序与误报防护

每个 host-driven case 在设备上先输出 `VISUAL_CASES_START`（带 runId），再复用同一个方法发布 `RENDER_BACKEND`/`RENDER_BACKEND_FAIL`，然后才运行场景。原因是 Python gate 按当前 runId 切日志：`RENDER_BACKEND` 必须在 `VISUAL_CASES_START` 之后，才会落在本轮切片里被校验；落在 START 之前会出现在切片外，永远校验不到，或混入上一轮残留。失败提示只在设备明确输出 `Missing visual markers for <case-id>: <...>` 行、且该行里真包含对应 marker 名时才提示该 marker 缺失；case 通过时正常输出的 marker 名不会误报成“缺失”。

### 一层失败不阻断后续层取证

HAP/Hypium 运行门禁内部有两层证据：Hypium 汇总与视觉/golden 用例。有人会担心：“Hypium 一坏，后面是不是就不跑了，看不到画面证据？”不会。规则用小白能懂的话说清楚：

- **一层失败不会叫停后续层取证。** Hypium 汇总不过时，只要当前门禁本来要跑视觉层（`--modules` 含 `ui` 或 `all`），Python gate 会照样把每个可运行的视觉/golden 用例跑完，再下结论。
- **最终仍然算失败。** Hypium 已经败了，无论视觉层是全过还是也败，整体门禁一律记为失败，不会因为视觉层过了就翻盘成通过，也不会被偷偷改成跳过/通过。
- **两层的证据都保留。** 报告里同时能看到 Hypium 的 PASS/FAIL/汇总失败，以及视觉层的 PASS/SKIP/FAIL。两层用例名互不重叠（Hypium 用 `hypium.*`，视觉用 `visual.*`），不会一个失败把另一层的证据挤掉。
- **根因会说明白。** 面向人的根因会直接写清“Hypium 汇总已失败、继续收集视觉证据、整体仍失败”，视觉也败时还会附上视觉层的根因。
- **不跑视觉层时仍然立即失败。** 如果当前 `--modules` 不含 `ui`/`all`，本来就不该跑视觉层，那 Hypium 一失败就立刻报失败、不会再去找视觉证据——这是预期行为，不是被吞掉。

一句话：先败的那一层不会让你看不到后面几层的证据，但它定下的“失败”结论不会被后面几层翻盘。该规则只作用于“是否继续取证”，不改变任何一层的通过标准本身。

### `compose/integration-tests/ohos-test-hap/build_test_hap.sh`

HAP 构建入口。职责：

- 根据 `--modules` 选择需要编译进 test launcher 的模块。
- 编译 selected modules 的 OHOS klib。
- link `ohos-test-launcher` 的 `libkn.so`。
- 拷贝 `libkn.so` 和 `libkn_api.h` 到 HAP entry。
- 调用 hvigor 构建 main HAP 和 ohosTest HAP。

### `compose/integration-tests/ohos-test-launcher`

Kotlin/Native test launcher。职责：

- 聚合 selected modules 的 `ohosInstrumentedTest` 源集。
- 导出供 NAPI 调用的 C ABI。
- 创建 `ComposeArkUIViewController`。
- 运行 Compose UI foundation API tests。
- 承载 HAP real rendering visual tests。

关键文件：

```text
Launcher.kt
OhosRenderingVisualTestCatalog.kt
RealRenderingTestContent.kt
ArkUIViewControllerCAbi.kt
```

### `compose/integration-tests/ohos-test-hap`

OpenHarmony HAP 测试壳。职责：

- 提供 ArkTS 页面。
- 注册 NAPI bridge。
- 注册 ArkUIView test builders。
- 运行 Hypium 测试。
- 读取 host 传入的 rendering visual test index，并只渲染当前 rendering visual test。

关键文件：

```text
entry/src/main/cpp/napi_init.cpp
entry/src/main/cpp/types/libentry/Index.d.ts
entry/src/main/ets/pages/TestPage.ets
entry/src/main/ets/pages/TestInterops.ets
entry/src/ohosTest/ets/testrunner/OpenHarmonyTestRunner.ets
```

## Computation-Runtime Tests

Computation-runtime tests 用于验证不需要真实 UI 环境的逻辑，新增用例通过 `ohosComputationTest()` 声明。

```mermaid
sequenceDiagram
    participant Hypium
    participant NAPI
    participant Registry as OhosComputationTestRegistry
    participant Test as Test Case

    Hypium->>NAPI: getComputationTestCount()
    Hypium->>NAPI: runComputationTest(index)
    NAPI->>Registry: OHOS_ComputationTest_run(index)
    Registry->>Test: invoke block
    Test-->>Registry: pass / throw AssertionError
    Registry-->>NAPI: result
    NAPI-->>Hypium: status
```

适合放在 computation-runtime tests 的能力：

- Snapshot 状态逻辑。
- Compose Runtime 状态 API。
- collection 行为。
- 与平台无关的 Kotlin API。

Computation-runtime tests 的优势是结果能被 Hypium 原生汇总，失败定位清晰。限制是不能覆盖真实 ArkUI 生命周期。

## Compose UI Foundation API Tests

Compose UI foundation API tests 在 In-App 环境中运行，但不要求真实 `ArkUIView` 被创建，新增用例通过 `ohosUiFoundationTest()` 声明。

```text
InAppTestArkUIViewController()
  -> shouldRunUiFoundationTests()
  -> runUiFoundationTests()
  -> OhosInAppTestResults.results
  -> NAPI getInAppTestResult*
  -> TestPage 展示和汇总
```

适合放在 Compose UI foundation API tests 的能力：

- `Color`、`Size`、`Rect`。
- `Density`、`Constraints`。
- Snapshot 与 layout 相关 API 的轻量验证。
- Compose UI foundation / rendering-adjacent API。

Compose UI foundation API tests 的价值是可以复用 In-App 环境和 Compose UI API，但避免引入真实 ArkTS view 的不确定性。
Compose UI foundation API tests 不验证真实渲染管线；composition/layout/draw/backend/present 和像素正确性必须进入 HAP real rendering visual tests。

## HAP Real Rendering Visual Cases

HAP real rendering visual tests 用于在 HAP 页面中真实创建 Compose controller 和可视内容，新增用例通过 `ohosComposeRenderingVisualTest()` 或 `ohosArkUiInteropRenderingVisualTest()` 声明。当前 case 同时覆盖 Compose 组件渲染和 `ArkUIView` interop，不应被限定为 ArkUIView-only。

```mermaid
sequenceDiagram
    participant Host as Python/Hypium Host
    participant Page as TestPage.ets
    participant NAPI
    participant Registry as OhosRenderingVisualTestCatalog
    participant Controller as ComposeArkUIViewController
    participant Content as RealRenderingTestContent
    participant ArkUI as ArkUIView Builder
    participant Holder as OhosInAppTestResults

    Host->>Page: aa start --pi composeRenderingVisualTestCaseIndex <index>
    Page->>NAPI: getRenderingVisualTestCaseCount()
    Page->>NAPI: getRenderingVisualTestCaseId/Suite/Title/Viewport/RequiresInput()
    Page-->>Host: VISUAL_CASES_CATALOG total=N
    loop host-driven each rendering visual test
        Host->>Page: aa start selected index
        Page->>NAPI: setRenderingVisualTestCaseActive(index)
        Page->>NAPI: InAppTestArkUIViewController()
        NAPI->>Controller: create controller
        Controller->>Content: compose active case
        Content->>Holder: selected marker
        Content->>ArkUI: create ArkUIView(name)
        ArkUI-->>Content: onCreate / updater
        Content->>Holder: ArkUIView markers
        Page->>NAPI: poll getInAppTestResult*
        Page-->>Host: VISUAL_GOLDEN_SAMPLE
        Host->>Host: capture PNG + pixel-by-pixel golden diff
        Page-->>Host: VISUAL_CASE_DONE
    end
    Host->>Host: aggregate VISUAL_CASES_DONE
```

HAP real rendering visual tests 的核心约束：

- `RealRenderingTestContent.kt` 必须和 launcher 中相关 composable 入口保持一致，避免 Kotlin/Native + Compose 编译器跨包链接问题。
- 每个 rendering visual test 必须有稳定 `id`。
- 断言 marker 必须 case-scoped，避免多个 case 结果互相污染。
- CI 不依赖人工点击；需要输入的 case 由公共 gate 根据 ROI 自动注入点击。截图只用于机器像素断言，不用于人工判读。

## Visual Case Registry 模型

Rendering visual test 描述的是“要测什么”和“需要怎样的 viewport/ROI”，而不是“页面如何摆放”。HAP 页面默认提供全屏测试宿主，case 只在确有必要时声明较小的 `RenderingVisualViewport`。

```kotlin
internal data class RenderingVisualViewport(
    val widthPercent: Int = 100,
    val heightPercent: Int = 100,
    val minWidth: Int = 1,
    val minHeight: Int = 1
)

internal data class RenderingVisualTestCase(
    val id: String,
    val suite: String,
    val title: String,
    val kind: RenderingVisualContentKind,
    val viewport: RenderingVisualViewport = RenderingVisualViewport(),
    val interopName: String = "",
    val requiresInput: Boolean = false,
    val composeContent: (@Composable (String) -> Unit)? = null
)
```

面向开发者的新增用例入口保持统一：

```kotlin
ohosComputationTest("state.case", "StateTests") { ... }
ohosUiFoundationTest("ui_foundation.case") { ... }
ohosComposeRenderingVisualTest("compose.case", "Compose", "Case") { casePrefix -> ... }
ohosArkUiInteropRenderingVisualTest("arkui.case", "ArkUIView", "Case", interopName = "ohosCase")
ohosRenderingVisualResult(casePrefix, "my_marker", passed = true)
```

设计原则：

- case 增长时扩展 registry，不扩展页面 layout。
- Compose rendering visual test 在 registry 中同时声明 metadata 和 `composeContent`，避免新增 case 时漏接内容分发；ArkUIView rendering visual test 在 registry 中同时声明 `interopName` 和输入需求。
- 页面只负责稳定全屏宿主、可选调试面板和自动执行。
- case 通常使用默认全屏 viewport；需要模拟较小目标时才声明 `RenderingVisualViewport`。
- 内置 rendering visual test 使用居中的稳定截图 viewport，避免 display screenshot 把系统通知横幅等外部 overlay 录进 golden。
- 需要真实输入的 case 设置 `requiresInput`，由 gate 自动点击 ROI 中心并等待 case-scoped 输入 marker。

## CI Gate 设计

CI gate 分为 build gate 和 run gate。

Build gate：

```bash
busytown/ohos/ohos_compose_tests.sh \
  --gate hap \
  --mode build \
  --modules ui \
  --renderer-backend fusion-renderer
```

Run gate：

```bash
busytown/ohos/ohos_compose_tests.sh \
  --gate hap \
  --mode run \
  --modules ui \
  --renderer-backend fusion-renderer \
  --device "$HDC_TARGET" \
  --skip-hap-build
```

CI 需要覆盖两条 OpenHarmony 渲染管线时，应分别构建和运行：

```bash
for backend in fusion-renderer skia; do
  busytown/ohos/ohos_compose_tests.sh \
    --gate hap \
    --mode build \
    --modules ui \
    --renderer-backend "$backend"

  # 签名信息由 CI 环境注入，不能提交到 build-profile.json5。
  busytown/ohos/ohos_compose_tests.sh \
    --gate hap \
    --mode run \
    --modules ui \
    --renderer-backend "$backend" \
    --device "$HDC_TARGET" \
    --skip-hap-build
done
```

`--mode run` 只接受 signed HAP。如果构建只产出 unsigned HAP，gate 会失败并要求在本地或 CI 环境注入签名配置。签名材料和签名字段不能进入仓库提交。

`fusion-renderer` 和 `skia` 只表示待测运行时 backend；HAP 测试构建不会再把 core source set/link 模式直接绑定到该值。core 构建默认通过 `COMPOSE_OHOS_CORE_RENDERER_BACKEND=both` 传入 `compose.ohos.rendererbackend=both`，launcher 测试期望则通过 `compose.ohos.test.rendererbackend=<fusion-renderer|skia>` 生成。CI 不能只看构建参数判断覆盖了目标渲染管线，必须依赖运行时 `RENDER_BACKEND id=<id> name=<backend>` marker 作为准入条件。`cicd-toolkit` 的 smoke 入口也应保持 `COMPOSE_SMOKE_CORE_RENDERER_BACKEND=both`，不要把 core renderer 参数直接绑定成当前待测 backend。

Python gate 不解析页面 UI，也不写死单个 case 坐标。它只解析：

- Hypium 输出。
- `RENDER_BACKEND id=<id> name=<backend>`。
- `VISUAL_CASE_FAIL`。
- `VISUAL_GOLDEN_SAMPLE id=<id> golden=<golden-id> x=<px> y=<px> width=<px> height=<px> input=<true|false> channelTolerance=<n> maxDiffPixels=<n> maxDiffPercent=<n>`。
- `VISUAL_CASE_DONE id=<case-id> index=<i> passed=1 failed=0 catalogTotal=N`。
- Python gate 汇总的 `VISUAL_CASES_DONE total=N passed=<checked> skipped=<skipped> failed=0 hostDriven=true`。在未使用 suite/filter/quarantine 的全量校验中，`passed=N` 且 `skipped=0`。

收到 `VISUAL_GOLDEN_SAMPLE` 后，Python gate 会先按 `input=true` 通过 Hypium `UiDriver.touch((x, y))` 自动点击 ROI 中心，再通过 Hypium host adapter 执行设备 shell 和文件拉取。当前 Hypium `capture_screen()` 只提供 JPEG 路径，`CV.compare_image()` 是相似度/模板匹配，不是 golden baseline / per-pixel diff API；因此截图采集在 adapter 内保留无损 PNG 的 `snapshot_display -t png`，并用 `busytown/ohos/ohos_screenshot_assert.py` 裁剪 ROI，与 `compose/integration-tests/ohos-test-goldens` 中解析出的 golden image 做逐像素比较。这样 case 开发者只声明 golden id、是否需要输入和可接受容差，点击、截图、拉取、解码、diff 和 artifact 归档都由公共 gate 完成。

Golden PNG 的相对目录隐式定义 backend scope：

```text
compose/integration-tests/ohos-test-goldens/
├── <golden-id>.png
├── fusion-renderer/<golden-id>.png
└── skia/<golden-id>.png
```

根目录 PNG 是共享视觉契约，要求 Skia Renderer 和 Fusion Renderer 使用同一张 golden；子目录 PNG 是特定渲染管线的契约，只调度对应 backend。若两个子目录都存在同名 PNG，则两个 backend 分别断言自己的基线。共享 PNG 与任意同名特定渲染管线的 PNG 并存会被判为歧义并失败，避免依赖隐含优先级静默改变契约。

默认容差为 pixel-perfect：`channelTolerance=0`、`maxDiffPixels=0`、`maxDiffPercent=0`。需要放宽时必须在公共 probe 元数据中显式声明，避免每个 case 自行实现截图和像素解析。

这种设计让测试可以稳定集成到 CI，也让本地调试页面和自动化 gate 解耦。

## 与 iOS / Android 类似问题的关系

Android 和 iOS 也存在“纯逻辑测试”和“真实平台 UI 测试”分层。

- 纯逻辑可以在 host 或 Native test runner 中执行。
- 依赖真实 view、window、event loop、platform renderer 的测试必须进入 instrumented / device test。
- Compose Android 依赖 Activity、ComposeTestRule、Instrumentation。
- Compose iOS / Native 场景依赖平台 view controller、run loop 和 native binary。

OpenHarmony 的特殊点是 ArkTS、NAPI、HAP、`libkn.so` 和 `ArkUIView` 生命周期共同参与。因此需要一个 HAP 测试壳来补齐普通 `test.kexe` 缺失的环境。

当前架构与其他端的原则一致：平台 UI 相关能力进入平台 instrumented test，而不是强行塞进纯 Native binary。

## 模块接入策略

模块接入建议按依赖强度推进：

1. 纯 Kotlin / Runtime 模块先接 KN build gate。
2. 可通过 Hypium 验证的逻辑接 computation-runtime tests。
3. 需要 Compose UI API 但不需要真实 ArkUIView 的能力接 Compose UI foundation API tests。
4. 依赖 ArkUI interop、触摸、手势、真实渲染生命周期的能力接 HAP real rendering visual tests。

### 当前 KN 边界

- KN `smoke` 保留现有默认范围：`collection`、`runtime`、`runtime-retain`、`ui-geometry`、`ui-unit`、`ui-util`、`graphics-shapes`，以 `DEFAULT_KN_MODULES` 为准。
- 模块入选不代表已在当前版本验证通过；构建和真机执行结果以本次报告为准，失败不能被静默忽略。
- `graphics`、`animation`、`foundation`、`Material3` 等上游模块继续保留在从 `mpp/build.gradle.kts` 动态读取的 `full` 候选范围内，但这些 UI 相关模块当前需要接入 `HAP/Hypium` 测试入口，不能因为出现在 `full` 列表中就当作已经能够独立运行或已经通过。
- `full` 表示“应尝试接入的候选集合”，不是“全部通过清单”。迁移上游用例时，仍需按运行时依赖把用例注册到 `computation-runtime`、`Compose UI foundation` 或真实渲染测试入口。

不要用 `jvm()` 作为 OHOS UT 的替代。JVM 测试可以辅助 host 逻辑验证，但不能代表 OHOS target，也不能覆盖 OpenHarmony 平台生命周期。

## 扩展方向

当前已经具备：

- HAP 测试壳。
- Hypium computation-runtime tests。
- Hypium Python host adapter，负责设备安装、唤醒、点击、hilog 读取与文件拉取；依赖 CI 环境提供 `hypium` 及其 `xdevice` 运行依赖。
- In-App Compose UI foundation API results。
- OhosRenderingVisualTestCatalog。
- 自动 rendering visual test runner。
- CI Python gate marker 解析。
- UI screenshot/golden assertion gate。
- `fusion-renderer` / `skia` 双 backend 构建参数和运行时 backend marker 校验。

后续可扩展：

- 为 `RenderingVisualTestCase` 增加 `requiredMarkers`，让每个 case 自声明额外断言。
- 将当前 `requiresInput` 扩展为结构化 `action`，支持自动 tap / swipe / gesture。
- 将 viewport 内语义区域抽象为坐标计算器，避免 shell 绝对坐标。
- 增加更完整的失败 artifact 归档，例如截图、hilog 和采样点元数据打包上传。
- 按 module 输出更细粒度 summary，便于 CI 展示。
- 在 coverage 工具链成熟后，将覆盖率统计作为非阻塞报告或独立 gate。

## 本轮合入前验收要求

下文格式为合入前验收的示例形态，**不是**当前已通过的证据。实际通过与否由最新一次报告（`summary.json`、JUnit、运行日志）为准，不由本声明代替。以下示例不记录固定用例数、设备序列号、签名路径或本地绝对路径：

```text
Hypium（用例数由运行时汇总，不硬编码）:
Tests run: <N>, Failure: 0, Error: 0, Pass: <N>

Runtime backend:
fusion-renderer -> RENDER_BACKEND id=1 name=fusion-renderer
skia -> RENDER_BACKEND id=0 name=skia

Visual gate (case 总数由 catalog 动态得出):
VISUAL_CASES_DONE total=<N> passed=<N> failed=0 hostDriven=true

Golden gate:
checked=<N>, all different=0   # N 等于 catalog 中实际运行的 case 数
```

`<N>` 由 `RenderingVisualTestCatalog.kt` 的 catalog 大小与 Hypium 计算用例集运行时决定，文档不固定 case 个数或逐项静态列表。新增 case 后，catalog 总数与 golden 数量自动反映在运行汇总中。具体 case 列表请以 `RenderingVisualTestCatalog.kt` 为准。本轮新基础设施尚未完成双后端真机验收前，不要把上述格式当作已通过结论。

当前结论：

- HAP/Hypium runtime gate 已可在真机自动运行。
- HAP/Hypium runtime gate 会通过 `--renderer-backend fusion-renderer|skia` 分别构建两套产物，并用运行时 `RENDER_BACKEND` marker 校验实际 backend 身份。
- HAP real rendering visual tests 已覆盖 Compose 组件渲染和 ArkUIView 混排渲染；新增 case 后，需要在 CI/Hypium host 依赖配置好后重新执行两条 backend 的设备 golden gate。
- Rendering visual tests 已不依赖人工点按；需要输入的 case 由公共 gate 自动点击 ROI。
- Rendering visual tests 已具备公共 screenshot/golden 断言。
- CI gate 已可通过 `busytown/ohos/ohos_compose_tests.sh` 集成。
- 后续新增 rendering visual test 应优先走 registry，而不是改页面布局或 shell 坐标。

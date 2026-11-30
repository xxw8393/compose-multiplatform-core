# Compose OHOS Test Guide

本文说明当前 `compose-multiplatform-core` 在 OHOS 平台上的测试方案、执行原理和用例开发方式。目标是让开发者可以判断用例应放在哪一层，并按已有基础设施新增可被 CI 自动执行的测试。

## 目标

当前测试方案优先解决三个问题：

- 纯 Kotlin/Native 逻辑可以作为原生测试构建，必要时生成 `test.kexe`。
- 依赖 ArkUI、NAPI、Ability、HAP 生命周期的测试可以在真机 HAP 环境中自动运行。
- UI 与真实渲染相关测试不依赖人工点按，CI 只解析确定性的日志 marker、backend 身份、输入事件断言、截图 golden 和退出码。

日志隔离说明：KN 门禁按本次进程 PID 读取 `Konan_main` hilog，visual 门禁按本次应用 PID 加唯一 runId 读取 hilog，两者都不会清空设备全局日志（不调用 `hilog -r`）。

KN runner 同时识别 Kotlin/Native 的 `finished: <N> tests, <M> failed` 汇总和 GoogleTest 的最终汇总（`[==========] N tests from S test cases ran. (...)` + `[ PASSED ]` / `[ SKIPPED ]` / `[ FAILED ]` 计数，且 `P+K+F == N`）。失败报告首页会同时显示异常根因和失败用例名，`failures.txt` 保留可读上下文。

hilog 读取方式（小白版）：设备上只跑一条最简的、非阻塞、按 PID 隔离的查询 `hilog -x -P <PID>`，不再带尾部行数参数，也不在设备里 `grep`/`tail`/管道，更不清空全局日志。需要的“最后 N 行”在 Python 主机内存里裁剪，再交给上层按 runId 切片判结果。原因是不同 HarmonyOS 版本的 hilog 参数组合兼容性不同（有的版本拒绝 `-x` 和 `-z` 一起用，会返回参数不兼容错误，导致视觉 runner 收不到 `VISUAL_CASES_START` 而超时）。这样把“取哪段日志”这件事放在主机上，设备只负责兼容地查，代码跨版本更稳。

当前方案不强制覆盖率作为 gate。覆盖率可以在后续独立补充，测试可运行性和可集成性是当前优先级。

## 分层模型

### 一句话理解

- **KN 门禁**测“纯逻辑/基础类型”：collection、runtime、ui-geometry/unit/util 这类不需要屏幕的 Kotlin 代码。KN smoke 模块集可脱离 HAP 应用环境独立链接成 `test.kexe`（“HAP 应用环境”指只有装成 HAP 应用才有的桥接库、ArkUI、NAPI、签名等；KN `test.kexe` 不带这些）。
- **HAP full 门禁**测“UI/动画/触摸/渲染”：需要 ArkUI、Ability、NAPI、真实上屏的用例由 HAP `--tier full` 真机门禁承担，不由 KN 门禁覆盖。

这种拆分是有意的：KN `test.kexe` 不需要 HAP 应用环境，UI/动画模块传递依赖只有 HAP 应用里才有的桥接库与 Skiko 产物，强行塞进 KN 会引入未解析符号。因此 UI/动画/触摸输入的正式覆盖只由独立 HAP 真机门禁兑现。

### KN 构建门禁

KN 构建门禁面向不依赖 ArkUI 的纯逻辑模块，主要负责构建 Kotlin/Native `test.kexe`。

适用对象：

- Kotlin collection / runtime 纯逻辑。
- 不需要 OHOS Ability 生命周期。
- 不需要 NAPI、ArkTS、窗口、`ArkUIView` 或 UI 线程环境。

KN tier 与 CI 契约（`--kn-tier` 与 HAP `--tier` 相互独立）：

| KN tier | 模块集 | CI 角色 |
| --- | --- | --- |
| `smoke` | 现有默认模块集（以 `DEFAULT_KN_MODULES` 为准，通过状态以本次报告为准） | ✅ 正式 CI 契约：presubmit/protected/release 都要求 `smoke` |
| `legacy` | 与 `smoke` 相同，用于旧脚本兼容 | ⚠️ developer 兼容入口（模块集合一致，但仅作为本地/旧脚本兼容，不作为正式通过承诺） |
| `expanded` | smoke + 部分 UI/动画候选，只用于开发诊断 | ⚠️ developer 探索/兼容性诊断，不作为正式通过承诺 |
| `full` | expanded + `:mpp:testOhosArm64` 聚合（动态读取，不硬编码用例数）；包含 graphics、animation、foundation、Material3 等上游候选，不等于全部已可独立运行 | ⚠️ developer 探索/兼容性诊断，不作为正式通过承诺 |

### 当前模块状态（以最新真机报告为准）

- KN smoke 保留现有默认范围：`collection`、`runtime`、`runtime-retain`、`ui-geometry`、`ui-unit`、`ui-util`、`graphics-shapes`。
- 列入 smoke 不代表已在当前版本验证通过；构建和真机执行结果以本次报告为准，失败不能被静默忽略。
- `full` 会从 `mpp/build.gradle.kts` 动态读取现有 OHOS 候选。当前范围包含 `ui-text`、`ui`、`ui-graphics`、`ui-test`、`animation-core`、`foundation`、Material3 系列以及 collection/runtime 等。这个列表是“应尝试接入”的来源，不是“已全部通过”的清单。
- graphics、animation、foundation、Material3 等 UI 相关模块目前不能产出可直接在设备 shell 运行的独立 `test.kexe`；它们需要通过 HAP/Hypium 的 Compose UI foundation 或真实渲染测试接入。把模块列入 `full` 不会自动迁移上游用例，迁移时仍要把用例注册到相应 HAP 测试入口。

CI 正式档位要求：
- `presubmit` → `--kn-tier smoke`（代码只强制该 tier；典型用法为 `--mode build` 构建门禁，亦可 `--mode run`）。
- `protected` / `release` → `--kn-tier smoke` 且 `--mode run --run-kn-native`（必须在设备上真实执行 `test.kexe`；若设备策略阻止 shell 执行可写目录的原生二进制，门禁明确失败，不是可选跳过）。
- UI/动画/触摸/渲染的正式全量覆盖由独立 HAP `--tier full` 真机门禁承担，不由 KN 门禁负责。

`expanded`/`full` 中的 UI/animation 模块可能需要 HAP 应用环境，其正式覆盖由独立 HAP `--tier full` 真机门禁承担。`--kn-tier` 与 HAP `--tier` 相互独立。

构建命令（developer/presubmit link gate）：

```bash
busytown/ohos/ohos_compose_tests.sh --gate kn --mode build
```

protected/release 真机执行（必须 smoke + run + run-kn-native）：

```bash
busytown/ohos/ohos_compose_tests.sh \
  --gate kn \
  --kn-tier smoke \
  --kn-ci-profile protected \
  --mode run \
  --run-kn-native \
  --device <serial>
```

注意：`test.kexe` 在真机直接执行会受到设备策略、动态库路径和权限限制。`--mode run --run-kn-native` 是 protected/release 的硬性要求，不是可选诊断；若设备策略禁止从可写目录执行原生二进制，脚本会在执行测试前用系统二进制探测并给出明确失败原因（门禁失败，不静默跳过）。developer/presubmit 可只跑 link/build gate（`--mode build`）而不上设备。

### HAP/Hypium 运行门禁

HAP/Hypium 运行门禁面向需要 HAP 容器和真实 OHOS 运行环境的测试。

适用对象：

- Compose UI。
- ArkUI interop。
- `ComposeArkUIViewController`。
- 依赖 NAPI、Ability、ArkTS 页面或 HAP 包结构的测试。

运行命令：

```bash
busytown/ohos/ohos_compose_tests.sh \
  --gate hap \
  --mode run \
  --modules ui \
  --renderer-backend fusion-renderer \
  --device <serial>
```

`--mode run` 只接受 signed HAP。签名信息应由本地或 CI 环境临时注入，不能提交到 `compose/integration-tests/ohos-test-hap/build-profile.json5`。

复用已有 HAP：

```bash
busytown/ohos/ohos_compose_tests.sh \
  --gate hap \
  --mode run \
  --modules ui \
  --renderer-backend fusion-renderer \
  --device <serial> \
  --skip-hap-build
```

## HAP/Hypium 运行门禁内部测试类型

HAP/Hypium 运行门禁内部包含三个测试类型。

| 测试类型 | 新增用例入口 | 运行环境 |
| --- | --- | --- |
| 计算运行时测试 | `ohosComputationTest()` | Hypium + In-App |
| Compose UI 基础 API 测试 | `ohosUiFoundationTest()` | In-App |
| HAP 真实渲染视觉用例 | `ohosComposeRenderingVisualTest()` / `ohosArkUiInteropRenderingVisualTest()` | In-App + HAP 页面 |

判断规则：

```text
纯 Kotlin / Compose Runtime 逻辑
  -> KN 构建门禁，或 HAP/Hypium 运行门禁中的计算运行时测试

需要 Compose UI API，但不需要真实屏幕像素
  -> HAP/Hypium 运行门禁中的 Compose UI 基础 API 测试

需要真实 HAP 页面、真实渲染管线或屏幕像素
  -> HAP/Hypium 运行门禁中的 HAP 真实渲染视觉用例
```

Compose UI 基础 API 测试不覆盖真实渲染管线。它验证的是 HAP/libkn/NAPI 环境中的 Compose UI foundation API 可运行性，例如 Snapshot、Density、Constraints、Geometry、Color 等。真实 composition/layout/draw/backend/present 和像素结果由 HAP 真实渲染视觉用例覆盖。

## 执行流程

HAP/Hypium 运行门禁的完整链路如下：

```text
busytown/ohos/ohos_compose_tests.sh
  -> build_test_hap.sh
  -> 编译 selected modules klib
  -> link ohos-test-launcher libkn.so
  -> 拷贝 libkn.so / libkn_api.h 到 HAP
  -> hvigor 构建 main HAP + ohosTest HAP
  -> hdc install
  -> aa test 运行 Hypium
  -> Python/Hypium host 按 rendering visual test index 循环 aa start TestPage
  -> TestPage 输出 RENDER_BACKEND id/name
  -> TestPage 只渲染当前 rendering visual test
  -> hilog 输出 VISUAL_CASE_DONE / VISUAL_GOLDEN_SAMPLE
  -> Python gate 注入输入、截图、golden diff，并汇总通过或失败
```

Hypium 负责计算运行时测试，期望输出类似：

```text
Tests run: <N>, Failure: 0, Error: 0, Pass: <N>
TestFinished-ResultCode: 0
```

`<N>` 由当前 Hypium 计算运行时用例集动态报告，不硬编码。

Hypium 负责计算运行时测试；HAP 真实渲染视觉用例由 Python/Hypium host 逐 case 启动页面，页面只负责渲染当前 case 和输出 marker，不需要人工点击。CI 判断关键 marker：

```text
VISUAL_CASE_DONE id=<case-id> index=<i> passed=1 failed=0 catalogTotal=<N>
VISUAL_GOLDEN_SAMPLE id=<case-id> ...
```

出现以下任一情况，gate 失败：

```text
VISUAL_CASE_FAIL
VISUAL_GOLDEN_SAMPLE_FAIL
RENDER_BACKEND_FAIL
FAIL: visual.
FAIL: rendering.*arkUIView_
VISUAL_CASES_DONE ... failed>0
RENDER_BACKEND id/name 与 --renderer-backend 不一致
超时未出现 VISUAL_CASE_DONE 或 VISUAL_GOLDEN_SAMPLE
```

## Visual Case 自动化原理

Rendering visual test 使用 registry-driven + host-driven 方式组织。用例开发者注册 case 描述，页面根据 registry 自动布局并渲染当前 case；Python/Hypium host 负责 case lifecycle、输入注入、截图和结果汇总。

核心文件：

```text
compose/integration-tests/ohos-test-launcher/src/ohosArm64Main/kotlin/androidx/compose/ui/test/launcher/OhosRenderingVisualTestCatalog.kt
compose/integration-tests/ohos-test-launcher/src/ohosArm64Main/kotlin/androidx/compose/ui/test/launcher/RealRenderingTestContent.kt
compose/integration-tests/ohos-test-hap/entry/src/main/ets/pages/TestPage.ets
compose/integration-tests/ohos-test-hap/entry/src/main/ets/pages/TestInterops.ets
```

Rendering visual test 分为两类：

- `RenderingVisualContentKind.Compose`：纯 Compose 组件渲染，例如 `Box`、`Canvas`、`Layout`、`graphicsLayer`、`drawBehind`、后续稳定文本等。
- `RenderingVisualContentKind.ArkUIView`：Compose 与 ArkTS/ArkUI 原生 view 混排，例如 `ArkUIView` 创建、布局、输入。

Compose 组件 rendering visual test 示例：

```kotlin
ohosComposeRenderingVisualTest(
    id = "compose.color.blocks",
    suite = "Compose",
    title = "Color Blocks",
    composeContent = { casePrefix -> ComposeColorBlocksRenderingVisualTestCase(casePrefix) }
)
```

当前已内置一组来自 JetBrains Desktop `ComposeSceneTest` 与 skiko graphics layer 测试模式的基础 Compose 渲染迁移用例（如 Box size、Canvas translated/clipped、custom Layout offset/resized、LazyColumn 初始/滚动、graphicsLayer alpha/clip/rotation 等场景）。具体 case 列表与总数以 `RenderingVisualTestCatalog.kt` 为准，文档不固定逐项静态清单；新增 case 后由 catalog 与运行时 summary 自动反映。

ArkUIView 混排 rendering visual test 示例：

```kotlin
ohosArkUiInteropRenderingVisualTest(
    id = "arkui.touch.target",
    suite = "Interaction",
    title = "Touch Target",
    interopName = "ohosTestTouchTarget",
    requiresInput = true
)
```

字段含义：

| 字段 | 作用 |
| --- | --- |
| `id` | 稳定测试 ID，会进入日志 marker，必须唯一 |
| `suite` | 测试分组，用于页面展示 |
| `title` | 人类可读标题 |
| `viewport` | 可选 ROI 尺寸策略，默认占满测试宿主 |
| `kind` | `Compose` 或 `ArkUIView`，决定内容实现和必需 marker |
| `interopName` | ArkTS 侧注册的 `ArkUIView` builder 名称，仅 `ArkUIView` case 需要 |
| `requiresInput` | 是否需要 Python gate 自动向 ROI 中心注入点击 |

CI 运行时会：

1. 读取 rendering visual test 数量和元信息。
2. Python gate 从 index 0 开始，通过 `aa start --pi composeRenderingVisualTestCaseIndex <index>` 启动 HAP 页面。
3. `TestPage` 只激活当前 case，并重新 mount `InAppTestArkUIViewController()`。
4. 页面等待当前 case 的专属 marker 全部出现。
5. Compose case 等待 Compose 侧 case-scoped marker；ArkUIView case 额外等待 ArkTS 生命周期/可见区域 marker。
6. 需要输入的 ArkUIView case 同时在 `RenderingVisualTestCase.requiresInput` 和 ArkTS probe 的 `inputRequired` 中声明，Python gate 自动点击 ROI 中心并等待 case-scoped 输入 marker。
7. `TestPage` 根据当前 rendering visual test 和全屏测试宿主 bounds 输出 `VISUAL_GOLDEN_SAMPLE`，Python gate 自动截图、裁剪 ROI，并与 golden screenshot 做逐像素对比。
8. 页面输出 `VISUAL_CASE_DONE`，Python gate 进入下一个 index。
9. Python gate 跑完 catalog 中全部 case 后输出汇总结果。

每个 case 默认需要满足这些公共 marker：

```text
rendering.visual_case.<id>.selected
rendering.visual_case.<id>.compose_controller_content_composed
```

Compose case 还需要满足 Compose 侧内容 marker：

```text
rendering.visual_case.<id>.compose_visual_content_composed
```

ArkUIView case 还需要满足 ArkTS 侧 marker：

```text
rendering.visual_case.<id>.arkts_onAppear_event
rendering.visual_case.<id>.arkts_onAreaChange_event
rendering.visual_case.<id>.arkts_visual_bounds_valid
rendering.visual_case.<id>.arkts_visual_visible_area
```

需要输入的 case 还必须满足：

```text
rendering.visual_case.<id>.arkts_click_event
```

CI 不需要知道页面按钮在哪里；它只根据 `VISUAL_GOLDEN_SAMPLE` 中的 ROI 自动计算点击坐标。

marker 顺序与误报防护（小白版）：每个 host-driven case 在设备上先输出 `VISUAL_CASES_START`（带 runId），再复用同一个方法发布 `RENDER_BACKEND`/`RENDER_BACKEND_FAIL`，然后才运行场景。这样 `RENDER_BACKEND` 落在当前 runId 的日志切片里，Python gate 才能校验它（否则会落在 START 之前、切片外，永远校验不到，或混入上一轮的残留）。另外，失败提示只在设备明确输出 `Missing visual markers for <case-id>: <...>` 行、且该行里真包含对应 marker 名时才提示该 marker 缺失；case 通过时正常输出的 marker 名不会误报成“缺失”。

### Golden Screenshot 断言

所有 HAP 真实渲染视觉用例都必须提供机器可判定的 screenshot/golden 断言。该机制对齐 AndroidX 现有 screenshot test 形态：测试输出本次实际截图，和已审核的基准截图比较，失败时保留本次截图、基准截图和差异图等结果文件。

1. Compose case 在 Compose 内容中写入 case-scoped marker；ArkUIView case 由 ArkTS probe 在 `onAreaChange` 后写入 bounds / visible-area marker。
2. `TestPage` 查询全屏测试宿主的屏幕区域，结合当前 `RenderingVisualTestCase.viewport` 计算 ROI，并输出稳定日志：

```text
VISUAL_GOLDEN_SAMPLE id=<case-id> golden=<golden-id> x=<px> y=<px> width=<px> height=<px> input=<true|false> channelTolerance=<n> maxDiffPixels=<n> maxDiffPercent=<n>
```

3. `busytown/ohos/ohos_compose_tests.py` 通过 Hypium host adapter 使用 `aa start --pi composeRenderingVisualTestCaseIndex <index>` 启动当前 case，并通过 hilog 读取 `VISUAL_CASES_CATALOG` / `VISUAL_CASE_DONE`。
4. 若 `input=true`，`busytown/ohos/ohos_compose_tests.py` 会通过 Hypium host adapter 调用 `UiDriver.touch((x, y))` 点击 ROI 中心，等待 case 写入输入 marker。
5. `busytown/ohos/ohos_compose_tests.py` 看到 sample 后通过 Hypium host adapter 管理设备 shell 和文件拉取。当前 Hypium `capture_screen()` 只提供 JPEG 路径，不适合 pixel-perfect golden，因此截图采集仍使用无损 PNG 的 `snapshot_display -t png`，但调用被集中封装在 `busytown/ohos/ohos_hypium_device.py` 中。
6. Python gate 根据 golden PNG 所在目录推导 backend scope，再由 `busytown/ohos/ohos_screenshot_assert.py` 裁剪 ROI 并做逐像素比较。Hypium `CV.compare_image()` 是相似度/模板匹配能力，不替代这里的 golden comparator。
7. 任一 case 的 golden 断言失败，HAP/Hypium 运行门禁立即失败，并输出本次截图 / 基准截图 / 差异图。

开发者通常只需要使用统一的 `OhosTestProbe`：

```ts
OhosTestProbe({
  caseId: 'arkui.my.case',
  title: 'My Case',
  subtitle: 'golden checked',
  probeBackgroundColor: '#2E7D32'
})
```

当前 golden id 由 HAP 页面统一生成，规则是把 rendering visual test id 中的 `.` 替换为 `_`。例如 `arkui.label.medium` 对应：

```text
compose/integration-tests/ohos-test-goldens/arkui_label_medium.png
```

当前不支持在单个 `OhosTestProbe` 上覆盖 golden id 或容差。默认是 pixel-perfect，即 `channelTolerance=0`、`maxDiffPixels=0`、`maxDiffPercent=0`。若临时诊断需要放宽全局容差，可通过 `busytown/ohos/ohos_compose_tests.sh` 的 `--golden-channel-tolerance`、`--golden-max-diff-pixels`、`--golden-max-diff-percent` 覆盖；CI gate 不建议放宽这些值。

`--golden-dir` 指向 golden 根目录。PNG 的相对位置就是用例的 backend scope，不需要在用例 API 中重复声明：

```text
compose/integration-tests/ohos-test-goldens/
├── <golden-id>.png                    # 公共基线：Fusion Renderer 和 Skia Renderer 都必须通过
├── fusion-renderer/
│   └── <golden-id>.png                # 仅 Fusion Renderer 执行和断言
└── skia/
    └── <golden-id>.png                # 仅 Skia Renderer 执行和断言
```

公共目录中的 golden 表示跨 backend 视觉契约。两条渲染管线都运行该 case，并对同一张 PNG 做像素断言。放入 `fusion-renderer/` 或 `skia/` 后，用例变为特定渲染管线的：当前 backend 没有对应 PNG 时，host 会在启动 Ability 前自动跳过；若两个子目录都存在同名 PNG，则两个 backend 各自使用自己的基线。

同一个 golden id 不能同时出现在公共目录和 backend 子目录；这种布局语义不明确，gate 会直接失败。校验模式下三个位置都不存在也会失败。首次使用 `--update-goldens` 且不存在任何基线时，默认写入公共目录；若已经存在任一特定渲染管线的 PNG，则为另一 backend 执行 `--update-goldens` 会写入对应的 backend 子目录。

首次新增 rendering visual test 时，先用一条渲染管线生成待审核 golden，再分别用两条渲染管线运行校验确认共享基线：

```bash
bash compose/integration-tests/ohos-test-hap/build_test_hap.sh \
  --modules ui \
  --renderer-backend skia

bash busytown/ohos/ohos_compose_tests.sh \
  --gate hap \
  --mode run \
  --modules ui \
  --renderer-backend skia \
  --device <serial> \
  --skip-hap-build \
  --update-goldens

for backend in fusion-renderer skia; do
  bash compose/integration-tests/ohos-test-hap/build_test_hap.sh \
    --modules ui \
    --renderer-backend "$backend"

  bash busytown/ohos/ohos_compose_tests.sh \
    --gate hap \
    --mode run \
    --modules ui \
    --renderer-backend "$backend" \
    --device <serial> \
    --skip-hap-build
done
```

生成的 golden 需要人工确认后随代码提交。CI 默认不更新 golden，只做校验。公共 golden 的日志会包含 `goldenScope=shared requiredBackends=fusion-renderer,skia`，特定渲染管线的 golden 则包含实际要求的 backend 集合。CI 必须保留 Skia 与 Fusion Renderer 两个运行任务，才能完整兑现公共 golden 的双 backend 契约。

## 新增计算运行时测试

适用：

- Snapshot。
- `mutableStateOf`。
- collection。
- runtime 纯逻辑。
- 不需要 UI controller 的 API。

### 已接入模块内新增 case

以 `compose:ui:ui` 为例，计算运行时测试位于：

```text
compose/ui/ui/src/ohosInstrumentedTest/kotlin/androidx/compose/ui/test/UiTestCases.kt
```

在对应 `registerXxxTests()` 方法中注册新 case，或新增私有方法后从 `registerAll()` 调用：

```kotlin
ohosComputationTest("state.mutableStateOf_update_value", "StateTests") {
    val state = mutableStateOf(0)
    state.value = 1
    if (state.value != 1) {
        throw AssertionError("state should update")
    }
}
```

要求：

- 测试名使用 `<domain>.<scenario>`。
- suite 使用稳定分组名。
- 失败时抛 `AssertionError`。
- 不依赖 ArkUI、window、Ability 或 NAPI。

验证命令：

```bash
bash compose/integration-tests/ohos-test-hap/build_test_hap.sh \
  --modules ui \
  --renderer-backend fusion-renderer

bash busytown/ohos/ohos_compose_tests.sh \
  --gate hap \
  --mode run \
  --modules ui \
  --renderer-backend fusion-renderer \
  --device <serial> \
  --skip-hap-build
```

### 新模块接入计算运行时测试

大规模接入新模块时，先从可复制模板开始：`compose/integration-tests/ohos-test-launcher/README_MODULE_ONBOARDING.md`。该模板列出了接入一个模块必须同步更新的四个地方（Python 白名单、`build_test_hap.sh`、`build.gradle`、`OhosTestModuleCatalog.kt`），`--self-test` 会在四者漂移时直接失败。

如果模块还没有接入 HAP/Hypium 运行门禁，需要补齐四处：

1. 新增测试源集：

```text
<module>/src/ohosInstrumentedTest/kotlin/.../XxxTestCases.kt
```

文件中提供稳定入口：

```kotlin
object XxxTestCases {
    fun registerAll() {
        ohosComputationTest("domain.scenario", "XxxTests") {
            // assertion body
        }
    }
}
```

2. 在 `compose/integration-tests/ohos-test-launcher/build.gradle` 中补 sourceDir 和 dependency：

```groovy
if (includeAll || testModules.contains("xxx")) {
    kotlin.srcDir("../../path/to/xxx/src/ohosInstrumentedTest/kotlin")
}

dependencies {
    if (includeAll || testModules.contains("xxx")) {
        add("ohosArm64MainImplementation", project(":compose:path:xxx"))
    }
}
```

3. 在同一文件的 `generateTestModules` 中补注册：

```groovy
if (includeAll || testModules.contains("xxx")) sb.append("    XxxTestCases.registerAll()\n")
```

4. 在 `compose/integration-tests/ohos-test-hap/build_test_hap.sh` 中补 `--modules` 帮助文本和需要预编译的 Gradle task。同时把新 id 加入 `case` 合法 id 行，并加入 `busytown/ohos/ohos_compose_tests.py` 的 `HAP_TEST_MODULES` 与 `OhosTestModuleCatalog.kt`，四处必须一致（`--self-test` 守护）。

新增模块后至少跑：

```bash
bash compose/integration-tests/ohos-test-hap/build_test_hap.sh \
  --modules xxx \
  --renderer-backend fusion-renderer

bash busytown/ohos/ohos_compose_tests.sh \
  --gate hap \
  --mode run \
  --modules xxx \
  --renderer-backend fusion-renderer \
  --device <serial> \
  --skip-hap-build
```

## 新增 Compose UI 基础 API 测试

适用：

- `Size`、`Rect`、`Color`、`Density`、`Constraints`。
- Snapshot / layout 相关 API 的轻量验证。
- 不需要真实 `ArkUIView` 被创建。

Compose UI 基础 API 测试不应用来验证真实渲染管线。若用例需要真实 layout/draw/backend/pixel 或平台 view 生命周期，应放入 HAP 真实渲染视觉用例。

入口：

```text
compose/ui/ui/src/ohosInstrumentedTest/kotlin/androidx/compose/ui/test/InAppTestEntryPoint.kt
```

写法：

```kotlin
ohosUiFoundationTest("ui_foundation.color_copy") {
    val original = Color.Red
    val modified = original.copy(alpha = 0.5f)
    if (kotlin.math.abs(modified.alpha - 0.5f) > 0.01f) {
        throw AssertionError("alpha should be ~0.5")
    }
}
```

要求：

- 新增用例通过 `ohosUiFoundationTest()` 声明；名称使用 `ui_foundation.` 前缀，避免和真实渲染管线测试混淆。
- 不直接写 `OhosInAppTestResults`；结果由 `ohosUiFoundationTest()` 统一写入。
- 浮点比较使用容差。
- 不在这里测试真实 `ArkUIView` 生命周期。

## 新增 HAP 真实渲染视觉用例

适用：

- 纯 Compose 组件真实上屏渲染，例如布局、绘制、Canvas、稳定文本。
- `ArkUIView` 创建、更新、尺寸、布局。
- Compose 与 ArkTS view interop。
- 后续触摸、点击、手势类用例。
- 需要真实 HAP 页面承载的测试。

### 新增 Compose 组件渲染 case

适合优先覆盖不依赖 ArkTS view 的 Compose 渲染能力。当前 baseline 已包含 `compose.color.blocks` 和 `compose.upstream.*`，它们覆盖稳定色块以及 JetBrains Desktop `ComposeSceneTest` / skiko graphics layer 测试模式中的 Box size、Canvas translated/clipped、custom Layout offset/resized、LazyColumn 初始/滚动状态、graphicsLayer offset/alpha/clip/rotation 场景，并通过 screenshot golden 做逐像素断言。

1. 在 `OhosRenderingVisualTestCatalog.kt` 中通过 `ohosComposeRenderingVisualTest()` 注册，并在同一处绑定 Compose 内容：

```kotlin
ohosComposeRenderingVisualTest(
    id = "compose.my.component",
    suite = "Compose",
    title = "My Component",
    composeContent = { casePrefix -> MyComposeRenderingVisualTestCase(casePrefix) }
)
```

2. Compose 内容必须写入 case-scoped marker：

```kotlin
@Composable
internal fun MyComposeRenderingVisualTestCase(casePrefix: String) {
    SideEffect {
        ohosRenderingVisualContentComposed(casePrefix)
    }

    Layout(
        modifier = Modifier.drawBehind {
            drawRect(Color(0xFF1F6FEB))
        },
        content = {},
        measurePolicy = { _, constraints ->
            layout(constraints.maxWidth, constraints.maxHeight) {}
        }
    )
}
```

要求：

- `composeContent` 必须显式填写；漏填会在 registry 初始化时失败，避免静默跑成默认 case。
- 不需要 `interopName`，也不需要 ArkTS builder。
- 必须复用公共 `VISUAL_GOLDEN_SAMPLE` 和 `ohos_screenshot_assert.py`，不要在 case 内自行截图或解析像素。
- 第一批 Compose 组件 golden 优先使用稳定色块、固定尺寸和确定性绘制；文字类 case 需要额外考虑字体、抗锯齿和系统版本差异。

### 新增 ArkUIView 混排 case

在 `OhosRenderingVisualTestCatalog.kt` 中通过 `ohosArkUiInteropRenderingVisualTest()` 新增：

```kotlin
ohosArkUiInteropRenderingVisualTest(
    id = "arkui.my.case",
    suite = "ArkUIView",
    title = "My Case",
    interopName = "ohosTestMyCase",
    requiresInput = false
)
```

要求：

- `id` 唯一、稳定，不使用空格。
- `viewport` 通常保持默认全屏；只有需要缩小 ROI 或保留边界区域时才显式设置。
- `interopName` 必须和 ArkTS builder 对齐。
- 需要真实点击/触摸断言时设置 `requiresInput = true`，并在 ArkTS probe 中声明 `inputRequired: true`。

注册 ArkTS builder：

在 `TestInterops.ets` 中注册对应 builder：

```ts
@Builder
function ohosTestMyCaseBuilder(args: TestLabelArgs) {
  OhosTestProbe({
    caseId: 'arkui.my.case',
    title: 'My Case',
    subtitle: 'golden checked',
    probeBackgroundColor: '#2E7D32',
    subtitleColor: '#E7F5EA',
    inputRequired: false,
    minWidth: 120,
    minHeight: 64
  })
}

export function registerOhosTestInteropBuilders() {
  registerComposeInteropBuilder('ohosTestLabel', ohosTestLabelBuilder)
  registerComposeInteropBuilder('ohosTestWideLabel', ohosTestWideLabelBuilder)
  registerComposeInteropBuilder('ohosTestTouchTarget', ohosTestTouchTargetBuilder)
  registerComposeInteropBuilder('ohosTestMyCase', ohosTestMyCaseBuilder)
}
```

### 选择 RenderingVisualViewport

默认 rendering visual test 会占满 HAP 页面中的测试宿主，这与 Android Compose instrumented screenshot test 的常见形态一致：页面只负责提供稳定宿主，case 内容自己决定要绘制什么，gate 从宿主 bounds 中裁剪 ROI 做 golden 对比。

当前内置视觉用例使用居中的稳定 viewport：`widthPercent = 100`、`heightPercent = 70`。原因是 OHOS 当前截图入口基于 display screenshot，系统通知横幅或状态区域可能覆盖屏幕顶部；内置 case 只验证测试内容 ROI，不把系统 overlay 纳入 golden。

大多数 case 不需要显式声明 viewport：

```kotlin
ohosComposeRenderingVisualTest(
    id = "compose.my.component",
    suite = "Compose",
    title = "My Component",
    composeContent = { casePrefix -> MyComposeRenderingVisualTestCase(casePrefix) }
)
```

只有当 case 需要保留边界、模拟较小组件或稳定输入区域时，才声明 `RenderingVisualViewport`：

```kotlin
ohosArkUiInteropRenderingVisualTest(
    id = "arkui.small.target",
    suite = "ArkUIView",
    title = "Small Target",
    viewport = RenderingVisualViewport(widthPercent = 60, heightPercent = 40, minWidth = 160, minHeight = 96),
    interopName = "ohosTestSmallTarget"
)
```

`TestPage` 会把全屏宿主 bounds 和 `RenderingVisualViewport` 共同转换成 ROI。开发者不需要修改 ArkTS 页面布局，也不需要在 shell 中写坐标。

### 增加 case-scoped 断言

当前基础断言包括：

- controller content composed。
- rendering visual test selected。
- Compose case 的 Compose 内容 composed marker。
- ArkUIView case 的 ArkTS `onAppear` / `onAreaChange` 事件。
- ArkUIView case 的 ArkTS 可见区域与最小尺寸。
- 需要输入的 case 必须有 ArkTS 或 Compose 侧输入事件 marker。
- 屏幕截图 golden diff。

如果新增 case 需要更多断言，应写成 case-scoped marker：

```kotlin
ohosRenderingVisualResult(casePrefix, "my_extra_assertion", condition)
```

然后在 `TestPage.ets` 的 `requiredVisualMarkers()` 中把该 marker 纳入等待条件，或者为 case 增加更结构化的 required marker 描述。不要复用非 case-scoped marker，否则多个 rendering visual test 会互相污染结果。

## 触摸 / 点击 / 手势用例建议

后续涉及触摸、点击、手势时，不建议由 shell 写死屏幕坐标。

推荐方向：

- 页面提供全屏测试宿主。
- case 通过 `RenderingVisualViewport` 声明 ROI 尺寸；默认 ROI 为完整测试宿主。
- case 只声明自己需要的交互区域，不直接声明屏幕绝对坐标。
- 自动 runner 根据测试宿主 bounds 和 ROI 计算坐标。
- Python gate 只消费公共 probe 输出的 marker 和 sample，不在单个 case 中写死坐标。

理想形态：

```kotlin
ohosArkUiInteropRenderingVisualTest(
    id = "pointer.tap.left",
    suite = "Pointer",
    title = "Tap Left",
    viewport = RenderingVisualViewport(widthPercent = 60, heightPercent = 40, minWidth = 160, minHeight = 96),
    interopName = "ohosPointerTapTarget",
    requiresInput = true
)
```

当前实现已经支持 `requiresInput` / `inputRequired` 的自动点击闭环。后续复杂手势再为 registry 增加 action 描述和页面执行器。

## CI 使用方式

本地 parser 与产物版本头自测（不需要设备）：

```bash
bash busytown/ohos/ohos_compose_tests_self_test.sh
```

该入口会执行 `ohos_vendor_info_self_test.py` 的 19 项版本头回归检查，覆盖环境变量优先级、空白处理、发布配置回退、增量更新、未变内容不重写、非法字符及缺失/重复/空配置拒绝。测试使用临时目录，通过 `cmake -P` 调用实际版本生成脚本；任何断言失败都会使 `--self-test` 返回非零并记录为失败，缺少 CMake 也不会跳过。

CMake 从 `CMAKE_COMMAND`（可执行文件路径）、`PATH` 或 `OHOS_SDK_HOME/native/build-tools/cmake/bin` 查找。只运行版本头检查时使用：

```bash
python3 busytown/ohos/ohos_vendor_info_self_test.py
```

只构建 HAP/Hypium 运行门禁：

```bash
busytown/ohos/ohos_compose_tests.sh \
  --gate hap \
  --mode build \
  --modules ui \
  --renderer-backend fusion-renderer
```

真机运行 HAP/Hypium 运行门禁：

```bash
busytown/ohos/ohos_compose_tests.sh \
  --gate hap \
  --mode run \
  --modules ui \
  --device <serial> \
  --renderer-backend fusion-renderer
```

CI 推荐最小 gate：

```bash
for backend in fusion-renderer skia; do
  busytown/ohos/ohos_compose_tests.sh \
    --gate hap \
    --mode build \
    --modules ui \
    --renderer-backend "$backend"

  # CI/local signing is injected outside the repository before run.
  busytown/ohos/ohos_compose_tests.sh \
    --gate hap \
    --mode run \
    --modules ui \
    --renderer-backend "$backend" \
    --device "$HDC_TARGET" \
    --skip-hap-build
done
```

### CI 分层（`--tier`）

`--tier` 把常用的 `--modules` / `--visual-suite` / quarantine 组合预设成稳定切片，避免各流水线各自维护参数：

| tier | modules | visual-suite | quarantine |
| --- | --- | --- | --- |
| `smoke` | `ui,runtime,graphics` | `Compose` | 生效 |
| `expanded` | `all` | 全量 | 生效 |
| `full` | `all` | 全量 | **忽略**（强制全量，不得隐藏 case） |
| `custom` | 用户传入 | 用户传入 | 用户传入 |

```bash
busytown/ohos/ohos_compose_tests.sh --tier smoke --gate hap --mode build
busytown/ohos/ohos_compose_tests.sh --tier full --gate hap --mode build --renderer-backend skia
```

`--tier full` 即使额外传了 `--quarantine-file` 也会忽略隔离，保证“全量”语义真实。visual-suite / case-filter 的跳过在 Python 侧按 index 硬跳过（不启动 ability），不改变设备侧 `catalogTotal`。

`busytown/ohos/ohos_compose_tests.sh` 是 CI shell 入口，只负责定位脚本目录并转发到 `busytown/ohos/ohos_compose_tests.py`。构建、安装、Hypium 输出解析、rendering visual test lifecycle、visual marker 解析、截图和 golden diff 都在 Python gate 中实现。设备安装、唤醒、按 case 参数启动页面、点击、hilog 读取和文件拉取通过 `busytown/ohos/ohos_hypium_device.py` 统一走 Hypium Python `UiDriver`；pixel-perfect golden comparator 保留在 `busytown/ohos/ohos_screenshot_assert.py`，因为 Hypium 当前没有 golden baseline / per-pixel diff API。

常用参数（`busytown/ohos/ohos_compose_tests.sh`）：

| 参数 | 说明 |
| --- | --- |
| `--gate kn\|hap\|all` | 选择门禁：kn=KN build gate，hap=HAP/Hypium runtime gate，all=两者。 |
| `--mode build\|run` | build 只构建；run 在设备上执行（run 需要 signed HAP）。 |
| `--modules <list>` | HAP 门禁选择的测试模块，逗号分隔（默认 `all`）；当前接受 `all`、`ui`、`geometry`、`unit`、`graphics`、`animation-core`、`runtime`、`material`，拼写错误会在入口直接失败。该列表与 `build_test_hap.sh`、`build.gradle`、`OhosTestModuleCatalog.kt` 四源一致，由 `--self-test` 守护。 |
| `--renderer-backend fusion-renderer\|skia` | 渲染管线（默认 `fusion-renderer`）。 |
| `--device <serial>` | 目标设备序列号；未传时自动选择唯一连接设备。 |
| `--skip-hap-build` | run 模式下复用已有 HAP，不重新构建。 |
| `--run-kn-native` | KN 门禁 run 模式下在设备上执行 `test.kexe`：`developer` 可选（仅诊断），`protected`/`release` 为硬性要求，不得跳过；若设备策略禁止从可写目录执行原生二进制，门禁会明确失败而非静默跳过。 |
| `--kn-modules <list>` | KN build gate 编译/运行的模块，逗号分隔；默认来自当前 KN tier / `DEFAULT_KN_MODULES`，实际列表由脚本动态输出、以源码为准（不在此固定个数）。 |
| `--golden-dir <path>` | golden 根目录（默认 `compose/integration-tests/ohos-test-goldens`）；根目录 PNG 为双 backend 共享基线，`fusion-renderer/`、`skia/` 子目录 PNG 为单 backend 基线。 |
| `--update-goldens` | 用本次实际截图更新 golden（人工审核后提交；CI 默认只校验）。 |
| `--golden-channel-tolerance <n>` | 临时放宽单通道容差（CI 不建议放宽）。 |
| `--golden-max-diff-pixels <n>` | 临时放宽最大差异像素数。 |
| `--golden-max-diff-percent <n>` | 临时放宽最大差异百分比。 |
| `--gradle-arg <arg>` | 追加额外 Gradle 参数，可重复；默认已含 `--no-daemon` 和 `-Pkotlin.native.cacheKind.ohosArm64=none`。 |
| `--visual-suite <name>` | 只运行 suite 等于该值的视觉用例（如 `Compose`、`Upstream ComposeScene`、`Upstream GraphicsLayer`、`ArkUIView`、`Interaction`）。空表示不限。 |
| `--visual-case-filter <substr>` | 只运行 id 含该子串的视觉用例。空表示不限。 |
| `--quarantine-file <path>` | markdown 隔离文件，列出的视觉用例 id 会被硬跳过（不启动 ability）。格式见 `compose/integration-tests/ohos-test-launcher/OHOS_TEST_QUARANTINE.md`；畸形行 fail-loud。 |
| `--tier custom\|smoke\|expanded\|full` | CI 分层预设（见下）。`custom` 不覆盖用户参数。 |
| `--self-test` | 运行 Python gate 的 parser/adapter 和产物版本头回归自测；需要 Python 3 与 CMake，不需设备。 |

注意：`fusion-renderer` 和 `skia` 模式只表示待测运行时 backend。HAP 测试构建会将 core source set/link 模式与运行时 backend 解耦：默认通过 `COMPOSE_OHOS_CORE_RENDERER_BACKEND=both` 传入 `compose.ohos.rendererbackend=both`，同时通过 `compose.ohos.test.rendererbackend=<fusion-renderer|skia>` 生成 launcher 测试期望值。最终是否真的跑在目标渲染管线上，由运行时 `RENDER_BACKEND id=<id> name=<backend>` marker 强制校验。CI smoke 也采用同样拆分：`COMPOSE_SMOKE_CORE_RENDERER_BACKEND` 默认 `both`，不要把 core renderer 参数直接绑定成当前待测 backend。

通过标准：

- HAP 构建成功。
- CI Python 环境安装 `hypium`、Hypium 的 `xdevice` 运行依赖和 `Pillow`；若公开 pip 源无法解析 `xdevice`，需要配置 OpenHarmony/DevEco 对应 Python 包源。
- Run gate 使用 signed HAP，且签名信息未写入仓库配置。
- Hypium `Failure: 0, Error: 0`。
- `TestFinished-ResultCode: 0`。
- `RENDER_BACKEND id=<id> name=<backend>` 与 `--renderer-backend` 一致。
- 每个 rendering visual test 都输出 `VISUAL_CASE_DONE id=<case-id> index=<i> passed=1 failed=0 catalogTotal=N`。
- Python gate 汇总输出 `VISUAL_CASES_DONE total=N passed=<checked> skipped=<skipped> failed=0 hostDriven=true`。未使用 suite/filter/quarantine 时应满足 `passed=N` 且 `skipped=0`。
- 无 `VISUAL_CASE_FAIL`。
- Golden screenshot 逐像素比较通过。

## 一层失败不阻断后续层取证

HAP/Hypium 运行门禁里有两层证据：先是 Hypium 汇总，后是视觉/golden 用例。有人会担心：“Hypium 一坏，后面是不是就不跑了，看不到画面证据？”不会。规则是这样：

- **一层失败不会叫停后续层取证。** Hypium 汇总不通过时，只要当前门禁本来要跑视觉层（`--modules` 含 `ui` 或 `all`），Python gate 会照样把每个可运行的视觉/golden 用例跑完，再下结论。
- **最终仍然算失败。** Hypium 已经败了，无论视觉层是全过还是也败，整体门禁一律记为失败，不会因为视觉层过了就翻盘成通过，也不会被偷偷改成跳过/通过。
- **两层的证据都保留。** 报告里同时能看到 Hypium 的 PASS/FAIL/汇总失败，以及视觉层的 PASS/SKIP/FAIL。两层用例名互不重叠（Hypium 用 `hypium.*`，视觉用 `visual.*`），不会一个失败把另一层的证据挤掉。
- **根因会说明白。** 面向人的根因会直接写清“Hypium 汇总已失败、继续收集视觉证据、整体仍失败”，视觉也败时还会附上视觉层的根因。
- **不跑视觉层时仍然立即失败。** 如果当前 `--modules` 不含 `ui`/`all`，本来就不该跑视觉层，那 Hypium 一失败就立刻报失败、不会再去找视觉证据——这是预期行为，不是被吞掉。

一句话：先败的那一层不会让你看不到后面几层的证据，但它定下的“失败”结论不会被后面几层翻盘。

## 失败后先看哪里

失败时按以下顺序定位，报告文件都在 `--report-dir` 下（未传则用临时目录，路径见运行日志）：

1. **`summary.txt`**：先看失败用例列表和根因摘要（中文“失败定位”段）。
2. **`failures.txt`**：看每个失败用例的完整上下文（Hypium 输出、hilog 片段、脱敏后的上下文）。
3. **`logs/<case>.log`**：单个用例的逐条日志，定位 marker 缺失/超时/像素差异的具体位置。
4. **`summary.json` / JUnit XML**：给 CI 消费的机器可读结果，包含每个 case 的 `status`、`executionState`、计数与 `failureMessage`；计数字段只有在实际测量到时才会出现，未测量时不输出。

字段说明（数量不在此硬编码，由运行时汇总）：

- `executionState`：该 case 的执行阶段。KN：`kn_build` PASS→`linked-not-executed`（只链接未上设备）；`kn_run` PASS→`executed`；KN FAIL/SKIP→`incomplete`。非 KN（如 HAP/Hypium）→`not-applicable`（默认）。
- `executedTestCount` / `failedTestCount`：KN `kn_run` 每模块 case 只要成功解析到执行摘要就携带本次 N/M 计数（PASS/FAIL 均可）；未解析到则省略该字段（不伪造成 0），消费者可区分“未测”与“零”。
- 失败用例的 `failureMessage` 已脱敏（`<DEVICE>`/`<HOME>`/`<WORKSPACE>`），不含原始 serial、home 或报告绝对路径。

> 说明：
> - “门禁”（gate）：一道通过/失败判定。
> - `backend`：渲染管线（`fusion-renderer` 或 `skia`）。
> - “硬跳过”：按 index 在 Python 侧直接跳过、不启动设备 ability，不改变设备侧 `catalogTotal`。
> - **marker**：设备或 gate 在 hilog 中输出的固定格式状态行（如 `VISUAL_CASE_DONE id=... index=... passed=1 failed=0 catalogTotal=N`、`finished: <N> tests, <M> failed`），Python gate 靠它判定结果。
> - **golden**：人工确认后随代码提交的基准截图，运行时把当前截图与它做逐像素比较；CI 默认只做校验，不自动覆盖 golden。
> - **catalog**：测试用例清单（如 `RenderingVisualTestCatalog.kt` 中声明的视觉用例列表）。

## 本轮合入前验收要求

下文格式为合入前验收的示例形态，**不是**当前已通过的证据。实际通过与否由最新一次报告（`summary.json`、JUnit、运行日志）为准，不由本声明代替。以下示例不记录固定用例数、设备序列号、签名路径或本地绝对路径：

```text
Hypium（用例数由运行时汇总，不硬编码）:
Tests run: <N>, Failure: 0, Error: 0, Pass: <N>

Runtime backend:
fusion-renderer -> RENDER_BACKEND id=1 name=fusion-renderer
skia -> RENDER_BACKEND id=0 name=skia

Visual gate (case 总数由 catalog 动态得出):
fusion-renderer -> VISUAL_CASES_DONE total=<N> passed=<N> failed=0 hostDriven=true
skia -> VISUAL_CASES_DONE total=<N> passed=<N> failed=0 hostDriven=true

Golden gate:
fusion-renderer -> checked=<N>, all different=0
skia -> checked=<N>, all different=0
触摸输入用例 -> 由 Hypium UiDriver.touch 自动点击并通过输入 marker / golden 断言
```

`<N>` 由 `RenderingVisualTestCatalog.kt` 的 catalog 大小与 Hypium 计算用例集运行时决定，文档不固定 case 个数或逐项静态列表。新增 case 后，catalog 总数与 golden 数量自动反映在运行汇总中。本轮新基础设施尚未完成双后端真机验收前，不要把上述格式当作已通过结论。

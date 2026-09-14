# OHOS Test Module Onboarding

本文件给出把一个新 Compose 模块接入 OHOS HAP/Hypium 运行门禁的可复制模板。

接入一个新模块需要同步更新**四个地方**，它们必须报告同一组模块 id，`busytown/ohos/ohos_compose_tests.sh --self-test` 会在四者漂移时直接失败：

1. `busytown/ohos/ohos_compose_tests.py` — `HAP_TEST_MODULES` 白名单。
2. `compose/integration-tests/ohos-test-hap/build_test_hap.sh` — `case` 合法 id 行 + `--modules` 帮助文本 + 预编译 Gradle task。
3. `compose/integration-tests/ohos-test-launcher/build.gradle` — `testModules.contains("<id>")` 的 srcDir / dependency / `registerAll()` 三处。
4. `compose/integration-tests/ohos-test-launcher/src/ohosArm64Main/kotlin/androidx/compose/ui/test/launcher/OhosTestModuleCatalog.kt` — `OhosTestModuleCatalog.modules` 条目。

> 只有当 Gradle srcDir、shell `case`、Python 白名单**都已接通**时，才把模块加入这四处的任意一处。仅声明 `ohos()` 目标但未接通 `ohosInstrumentedTest` 源集的模块（当前如 `ui-util`、`runtime-saveable`、`foundation`、`foundation-layout`）**不得**提前加入白名单，否则 `--modules <id>` 会过入口解析却在构建期失败，造成误导。

## 纯计算模块模板

适用：不依赖 ArkUI / NAPI / Ability 生命周期 / UI 线程的纯 Kotlin 逻辑（snapshot、state、collection、geometry、unit、graphics 枚举与数据类等）。

### 1. 新建测试源集

`<module>/src/ohosInstrumentedTest/kotlin/androidx/compose/ui/test/<Module>TestCases.kt`：

```kotlin
/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.test

import androidx.compose.ui.util.fastForEach

@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
object FastForEachTestCases {
    fun registerAll() {
        ohosComputationTest("mymodule.fastForEach_visits_all_items", "MyModuleTests") {
            val visited = mutableListOf<Int>()
            listOf(1, 2, 3).fastForEach { visited += it }
            if (visited != listOf(1, 2, 3)) error("visited=$visited")
        }
    }
}
```

约定（必须与现有 `UiTestCases.kt` 一致，否则编译不过）：

- `package androidx.compose.ui.test`。`ohosComputationTest` 是该包内的公开顶层函数；launcher 通过 `kotlin.srcDir("<module>/src/ohosInstrumentedTest/kotlin")` 把源码**直接编进 launcher 的 main 源集**（不是依赖其 klib），因此 case 文件必须与 launcher 共享同一个包。
- `@OptIn(kotlin.experimental.ExperimentalNativeApi::class)` 放在 `object` 上（非 file 级），与 `UiTestCases.kt` 一致。
- `object XxxTestCases` + `fun registerAll()`，`registerAll()` 是稳定入口，供 `generateTestModules` 生成的 `registerAllTestModules()` 调用。
- `ohosComputationTest(name, suite)` 的 `block` 接收者是 `OhosTestContext`，可用 `waitForIdle` / `waitUntil` / `delay`；纯计算 case 一般用不到。
- case 名称用 `<domain>.<scenario>` 风格，suite 用 `<Domain>Tests`。

### 2. 在 launcher build.gradle 接通

```groovy
// generateTestModules 里追加注册：
if (includeAll || testModules.contains("mymodule")) sb.append("    MyModuleTestCases.registerAll()\n")

// defaultSourceSet 里追加 srcDir：
if (includeAll || testModules.contains("mymodule")) {
    kotlin.srcDir("../../path/to/mymodule/src/ohosInstrumentedTest/kotlin")
}

// dependencies 里追加显式依赖（自文档化）：
if (includeAll || testModules.contains("mymodule")) {
    add("ohosArm64MainImplementation", project(":compose:path:mymodule"))
}
```

### 3. 在 build_test_hap.sh 接通

```bash
# case 合法 id 行追加：
ui|geometry|unit|graphics|animation-core|runtime|material|mymodule) ;;
# 帮助文本与预编译 task：
if has_test_module "mymodule"; then
    MODULE_ARGS="$MODULE_ARGS :compose:path:mymodule:compileKotlinOhosArm64"
fi
```

### 4. 在 Python 白名单 + Kotlin catalog 接通

`busytown/ohos/ohos_compose_tests.py`：

```python
HAP_TEST_MODULES = [
    "all",
    "ui",
    # ...existing...
    "mymodule",
]
```

`OhosTestModuleCatalog.kt`：

```kotlin
OhosTestModuleDescriptor(
    id = "mymodule",
    gradlePath = ":compose:path:mymodule",
    kind = OhosTestModuleKind.Computation,
    sourceSetPath = "../../path/to/mymodule/src/ohosInstrumentedTest/kotlin",
    registerCall = "MyModuleTestCases.registerAll()"
),
```

### 5. 验证

```bash
# 四源一致性 + parser/adapter 自测
bash busytown/ohos/ohos_compose_tests.sh --self-test

# 仅构建（不需签名/设备）
bash busytown/ohos/ohos_compose_tests.sh --gate hap --mode build --modules mymodule --renderer-backend fusion-renderer
bash busytown/ohos/ohos_compose_tests.sh --gate hap --mode build --modules mymodule --renderer-backend skia
```

## Compose UI 基础 API 模板

适用：需要 `@Composable` 上下文但不证明真实渲染的 API 验证。入口在 `compose/ui/ui/src/ohosInstrumentedTest/kotlin/androidx/compose/ui/test/InAppTestEntryPoint.kt`，用 `ohosUiFoundationTest()`，名称用 `ui_foundation.` 前缀。详见 `docs/ohos-compose-test-guide.md` 的“新增 Compose UI 基础 API 测试”。

## 真实渲染视觉用例模板

适用：需要像素级渲染、ArkUIView 互操作、触摸/手势。入口在 `RenderingVisualTestCatalog.kt`，用 `ohosComposeRenderingVisualTest()` / `ohosArkUiInteropRenderingVisualTest()`。这类 case 需要签名 HAP + CI 对齐设备录制 golden，详见同指南“新增 HAP 真实渲染视觉用例”。

## 不要引入的依赖

- 不要在 OHOS HAP 运行时门禁里引入 Android JUnit / Espresso。运行时门禁通过 Hypium/NAPI 驱动。
- 不要提交签名材料或本地 `build-profile.json5` 的签名字段。

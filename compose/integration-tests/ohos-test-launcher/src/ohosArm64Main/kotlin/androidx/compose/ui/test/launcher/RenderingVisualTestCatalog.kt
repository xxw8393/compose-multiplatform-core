/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:Suppress("FunctionName")
@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
)

package androidx.compose.ui.test.launcher

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.OhosComputationTestRegistry
import androidx.compose.ui.test.ohosRecordInAppTestResult
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.toKString

internal enum class RenderingVisualContentKind {
    Compose,
    ArkUIView,
}

internal data class RenderingVisualViewport(
    val widthPercent: Int = 100,
    val heightPercent: Int = 100,
    val minWidth: Int = 1,
    val minHeight: Int = 1,
) {
    val label: String
        get() = "${widthPercent}x${heightPercent}"
}

internal data class RenderingVisualTestCase(
    val id: String,
    val suite: String,
    val title: String,
    val kind: RenderingVisualContentKind,
    val viewport: RenderingVisualViewport = RenderingVisualViewport(),
    val interopName: String = "",
    val requiresInput: Boolean = false,
    val skiaParallelRendering: Boolean = false,
    val composeContent: (@Composable (String) -> Unit)? = null,
) {
    init {
        require(id.isNotBlank()) { "RenderingVisualTestCase id must not be blank" }
        require(kind != RenderingVisualContentKind.Compose || composeContent != null) {
            "Compose RenderingVisualTestCase '$id' must declare composeContent in OhosRenderingVisualTestCatalog.kt"
        }
        require(kind != RenderingVisualContentKind.ArkUIView || interopName.isNotBlank()) {
            "ArkUIView RenderingVisualTestCase '$id' must declare interopName in OhosRenderingVisualTestCatalog.kt"
        }
    }
}

internal fun ohosComposeRenderingVisualTest(
    id: String,
    suite: String,
    title: String,
    viewport: RenderingVisualViewport = RenderingVisualViewport(),
    skiaParallelRendering: Boolean = false,
    composeContent: @Composable (String) -> Unit,
): RenderingVisualTestCase =
    RenderingVisualTestCase(
        id = id,
        suite = suite,
        title = title,
        kind = RenderingVisualContentKind.Compose,
        viewport = viewport,
        skiaParallelRendering = skiaParallelRendering,
        composeContent = composeContent,
    )

internal fun ohosArkUiInteropRenderingVisualTest(
    id: String,
    suite: String,
    title: String,
    viewport: RenderingVisualViewport = RenderingVisualViewport(),
    interopName: String,
    requiresInput: Boolean = false,
): RenderingVisualTestCase =
    RenderingVisualTestCase(
        id = id,
        suite = suite,
        title = title,
        kind = RenderingVisualContentKind.ArkUIView,
        viewport = viewport,
        interopName = interopName,
        requiresInput = requiresInput,
    )

private val stableScreenshotViewport =
    RenderingVisualViewport(widthPercent = 100, heightPercent = 70)

internal object OhosRenderingVisualTestCatalog {
    private val cases =
        listOf(
            ohosComposeRenderingVisualTest(
                id = "compose.color.blocks",
                suite = "Compose",
                title = "Color Blocks",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    ComposeColorBlocksRenderingVisualTestCase(casePrefix)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.dma.image.external-bytes",
                suite = "Compose",
                title = "External Bytes DMA Image Gallery",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    ExternalBytesDmaImageRenderingVisualTestCase(casePrefix)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.image.rawfile.resource-handle",
                suite = "Compose",
                title = "Rawfile Resource Handle Image Gallery",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    RawFileResourceImageRenderingVisualTestCase(casePrefix)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.image.media-resource.resource-handle",
                suite = "Compose",
                title = "Media Resource Handle Image Gallery",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    MediaResourceImageRenderingVisualTestCase(casePrefix)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.box.initial",
                suite = "Upstream ComposeScene",
                title = "Box Initial",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamBoxRenderingVisualTestCase(casePrefix, fraction = 0.5f)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.box.resized",
                suite = "Upstream ComposeScene",
                title = "Box Resized",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamBoxRenderingVisualTestCase(casePrefix, fraction = 0.25f)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.canvas.translated",
                suite = "Upstream ComposeScene",
                title = "Canvas Translated",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamCanvasTranslatedRenderingVisualTestCase(casePrefix)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.canvas.clipped",
                suite = "Upstream ComposeScene",
                title = "Canvas Clipped",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamCanvasClippedRenderingVisualTestCase(casePrefix)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.layout.offset",
                suite = "Upstream ComposeScene",
                title = "Layout Offset",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamLayoutRenderingVisualTestCase(casePrefix, offsetFraction = 0.25f)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.layout.resized",
                suite = "Upstream ComposeScene",
                title = "Layout Resized",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamLayoutRenderingVisualTestCase(casePrefix, offsetFraction = 0f)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.layer.offset",
                suite = "Upstream ComposeScene",
                title = "Layer Offset",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamLayerOffsetRenderingVisualTestCase(casePrefix)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.lazycolumn.initial",
                suite = "Upstream ComposeScene",
                title = "LazyColumn Initial",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamLazyColumnRenderingVisualTestCase(casePrefix, firstVisibleItemIndex = 0)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.lazycolumn.scrolled",
                suite = "Upstream ComposeScene",
                title = "LazyColumn Scrolled",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamLazyColumnRenderingVisualTestCase(casePrefix, firstVisibleItemIndex = 2)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.graphicslayer.alpha",
                suite = "Upstream GraphicsLayer",
                title = "Alpha",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamGraphicsLayerAlphaRenderingVisualTestCase(casePrefix)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.graphicslayer.clip",
                suite = "Upstream GraphicsLayer",
                title = "Clip",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamGraphicsLayerClipRenderingVisualTestCase(casePrefix)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.upstream.graphicslayer.rotation",
                suite = "Upstream GraphicsLayer",
                title = "Rotation",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    UpstreamGraphicsLayerRotationRenderingVisualTestCase(casePrefix)
                },
            ),
            ohosArkUiInteropRenderingVisualTest(
                id = "arkui.label.medium",
                suite = "ArkUIView",
                title = "Label",
                viewport = stableScreenshotViewport,
                interopName = "ohosTestLabel",
            ),
            ohosArkUiInteropRenderingVisualTest(
                id = "arkui.label.wide",
                suite = "ArkUIView",
                title = "Wide Label",
                viewport = stableScreenshotViewport,
                interopName = "ohosTestWideLabel",
            ),
            ohosArkUiInteropRenderingVisualTest(
                id = "arkui.touch.target",
                suite = "Interaction",
                title = "Touch Target",
                viewport = stableScreenshotViewport,
                interopName = "ohosTestTouchTarget",
                requiresInput = true,
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.skia_parallel.single_instance.frames",
                suite = "Skia Parallel Rendering",
                title = "Single Instance Frames",
                viewport = stableScreenshotViewport,
                skiaParallelRendering = true,
                composeContent = { casePrefix ->
                    SkiaParallelSingleInstanceRenderingVisualTestCase(casePrefix)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "compose.ltpo.demand.business",
                suite = "LTPO",
                title = "LTPO Touch And Business Votes",
                composeContent = { casePrefix -> LtpoVotingTestContent(casePrefix) },
            ),
            ohosComposeRenderingVisualTest(
                id = "navigation3.split.parent_container.force_single_pane",
                suite = "Navigation3 SplitMode",
                title = "Parent container forces single pane",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix ->
                    Navigation3ParentContainerForceSinglePane(casePrefix)
                },
            ),
            ohosComposeRenderingVisualTest(
                id = "navigation3.split.nav_display.actual_split",
                suite = "Navigation3 SplitMode",
                title = "NavDisplay splits without parent container",
                viewport = stableScreenshotViewport,
                composeContent = { casePrefix -> Navigation3NavDisplaySplits(casePrefix) },
            ),
        )

    private var activeIndex = 0

    val count: Int
        get() = cases.size

    val activeCase: RenderingVisualTestCase
        get() = cases[activeIndex.coerceIn(cases.indices)]

    fun setActive(index: Int) {
        activeIndex = index.coerceIn(cases.indices)
    }

    fun caseAt(index: Int): RenderingVisualTestCase = cases.getOrElse(index) { cases.first() }
}

@CName("OHOS_RenderingVisualTest_getCount")
fun OHOS_RenderingVisualTest_getCount(): Int = OhosRenderingVisualTestCatalog.count

@CName("OHOS_RenderingVisualTest_getId")
fun OHOS_RenderingVisualTest_getId(index: Int): CPointer<ByteVar>? =
    OhosComputationTestRegistry.copyToCString(OhosRenderingVisualTestCatalog.caseAt(index).id)

@CName("OHOS_RenderingVisualTest_getSuite")
fun OHOS_RenderingVisualTest_getSuite(index: Int): CPointer<ByteVar>? =
    OhosComputationTestRegistry.copyToCString(OhosRenderingVisualTestCatalog.caseAt(index).suite)

@CName("OHOS_RenderingVisualTest_getTitle")
fun OHOS_RenderingVisualTest_getTitle(index: Int): CPointer<ByteVar>? =
    OhosComputationTestRegistry.copyToCString(OhosRenderingVisualTestCatalog.caseAt(index).title)

@CName("OHOS_RenderingVisualTest_getProfile")
fun OHOS_RenderingVisualTest_getProfile(index: Int): CPointer<ByteVar>? =
    OhosComputationTestRegistry.copyToCString(
        OhosRenderingVisualTestCatalog.caseAt(index).viewport.label
    )

@CName("OHOS_RenderingVisualTest_getKind")
fun OHOS_RenderingVisualTest_getKind(index: Int): CPointer<ByteVar>? =
    OhosComputationTestRegistry.copyToCString(
        OhosRenderingVisualTestCatalog.caseAt(index).kind.name
    )

@CName("OHOS_RenderingVisualTest_getViewportWidthPercent")
fun OHOS_RenderingVisualTest_getViewportWidthPercent(index: Int): Int =
    OhosRenderingVisualTestCatalog.caseAt(index).viewport.widthPercent

@CName("OHOS_RenderingVisualTest_getViewportHeightPercent")
fun OHOS_RenderingVisualTest_getViewportHeightPercent(index: Int): Int =
    OhosRenderingVisualTestCatalog.caseAt(index).viewport.heightPercent

@CName("OHOS_RenderingVisualTest_getViewportMinWidth")
fun OHOS_RenderingVisualTest_getViewportMinWidth(index: Int): Int =
    OhosRenderingVisualTestCatalog.caseAt(index).viewport.minWidth

@CName("OHOS_RenderingVisualTest_getViewportMinHeight")
fun OHOS_RenderingVisualTest_getViewportMinHeight(index: Int): Int =
    OhosRenderingVisualTestCatalog.caseAt(index).viewport.minHeight

@CName("OHOS_RenderingVisualTest_requiresInput")
fun OHOS_RenderingVisualTest_requiresInput(index: Int): Int =
    if (OhosRenderingVisualTestCatalog.caseAt(index).requiresInput) 1 else 0

@CName("OHOS_RenderingVisualTest_setActive")
fun OHOS_RenderingVisualTest_setActive(index: Int) {
    OhosRenderingVisualTestCatalog.setActive(index)
}

@CName("OHOS_InAppTestResult_record")
fun OHOS_InAppTestResult_record(name: CPointer<ByteVar>?, passed: Int) {
    if (name != null) {
        ohosRecordInAppTestResult(name.toKString(), passed != 0)
    }
}

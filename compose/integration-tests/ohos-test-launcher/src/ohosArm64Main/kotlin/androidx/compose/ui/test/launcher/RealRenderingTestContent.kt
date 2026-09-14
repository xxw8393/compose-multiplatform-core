/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.test.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.interop.ArkUIView
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.napi.js
import androidx.compose.ui.platform.LocalOhosImageDecodeContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.OhosImageLoadConfig
import androidx.compose.ui.res.OhosPainterResource
import androidx.compose.ui.res.loadImageBitmapWithNativeDma
import androidx.compose.ui.res.rememberOhosPainterResource
import androidx.compose.ui.test.ohosRecordInAppTestResult
import androidx.compose.ui.test.ohosRenderingVisualContentComposed
import androidx.compose.ui.test.ohosRenderingVisualResult
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun RealRenderingTestContent() {
    val visualCase = OhosRenderingVisualTestCatalog.activeCase
    val casePrefix = "rendering.visual_case.${visualCase.id}"

    SideEffect {
        ohosRecordInAppTestResult("rendering.compose_controller_content_composed")
        ohosRenderingVisualResult(casePrefix, "compose_controller_content_composed")
        ohosRenderingVisualResult(casePrefix, "selected")
    }

    Layout(
        content = {
            when (visualCase.kind) {
                RenderingVisualContentKind.Compose -> visualCase.composeContent?.invoke(casePrefix)
                    ?: MissingComposeRenderingVisualTestCase(visualCase, casePrefix)
                RenderingVisualContentKind.ArkUIView -> ArkUIViewRenderingVisualTestCase(visualCase, casePrefix)
            }
        },
        measurePolicy = { measurables, constraints ->
            val width = constraints.maxWidth.coerceAtLeast(constraints.minWidth)
            val height = constraints.maxHeight.coerceAtLeast(constraints.minHeight)
            val (childWidth, childHeight) = visualCase.viewport.sizeIn(width, height)
            val placeable = measurables.first().measure(Constraints.fixed(childWidth, childHeight))
            layout(width, height) {
                placeable.place((width - childWidth) / 2, (height - childHeight) / 2)
            }
        }
    )
}

@Composable
private fun ArkUIViewRenderingVisualTestCase(visualCase: RenderingVisualTestCase, casePrefix: String) {
    ArkUIView(
        name = visualCase.interopName,
        modifier = Modifier,
        parameter = js(),
        background = Color(0xFF2E7D32),
        updater = { view ->
            val updaterBound = view.id != null
            ohosRecordInAppTestResult("rendering.arkUIView_updater_bound", updaterBound)
            ohosRenderingVisualResult(casePrefix, "arkUIView_updater_bound", updaterBound)
        },
        onCreate = { view ->
            val created = view.name.isNotEmpty()
            ohosRecordInAppTestResult("rendering.arkUIView_onCreate", created)
            ohosRenderingVisualResult(casePrefix, "arkUIView_onCreate", created)
        },
        interactive = visualCase.requiresInput,
        tag = "ohos-test-${visualCase.id}"
    )
}

@Composable
private fun MissingComposeRenderingVisualTestCase(visualCase: RenderingVisualTestCase, casePrefix: String) {
    SideEffect {
        ohosRenderingVisualContentComposed(casePrefix, passed = false)
        ohosRenderingVisualResult(casePrefix, "missing_compose_content.${visualCase.id}", passed = false)
    }
}

@Composable
internal fun ComposeColorBlocksRenderingVisualTestCase(casePrefix: String) {
    ComposeVisualMarker(casePrefix)
    ColorBlocksContent()
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ExternalBytesDmaImageRenderingVisualTestCase(casePrefix: String) {
    ImageGalleryWithTargetSize { targetWidthPx, targetHeightPx ->
        WithImageDecodeSettings(useNativeDma = true) {
            val bytes = remember { renderingVisualExternalImageBytes() }
            val decodeContext = LocalOhosImageDecodeContext.current
            val images = produceState<List<ImageBitmap>>(
                emptyList(),
                bytes,
                decodeContext,
                targetWidthPx,
                targetHeightPx,
            ) {
                if (bytes.isEmpty()) return@produceState
                val decodedImages = mutableListOf<ImageBitmap>()
                for (index in 0 until IMAGE_GALLERY_ITEM_COUNT) {
                    decodedImages += loadImageBitmapWithNativeDma(
                        bytes = bytes,
                        decodeContext = decodeContext,
                        targetWidthPx = targetWidthPx,
                        targetHeightPx = targetHeightPx,
                        sourceKey = "visual_external_bytes_$index",
                        contentScale = ContentScale.Crop,
                        enableTargetSizeDecodeOverride = true,
                    ) ?: withContext(Dispatchers.Default) {
                        bytes.decodeToImageBitmap()
                    }
                }
                value = decodedImages
            }.value
            ImageBitmapGallery(images)
            ReportImageVisualResult(
                casePrefix = casePrefix,
                marker = "external_bytes_dma_image_ready",
                ready = images.size == IMAGE_GALLERY_ITEM_COUNT &&
                    images.all { it.isReadyForRenderer() },
            )
        }
    }
}

@Composable
internal fun RawFileResourceImageRenderingVisualTestCase(casePrefix: String) {
    ImageGalleryWithTargetSize { targetWidthPx, targetHeightPx ->
        WithImageDecodeSettings(useNativeDma = false) {
            val images = mutableListOf<OhosPainterResource>()
            repeat(IMAGE_GALLERY_ITEM_COUNT) {
                images += rememberOhosPainterResource(
                    path = "rawfile/image-cat.png",
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    contentScale = ContentScale.Crop,
                )
            }
            ResourceImageGallery(images)
            ReportImageVisualResult(
                casePrefix = casePrefix,
                marker = "rawfile_resource_handle_image_ready",
                ready = images.all { it.isReadyForRenderer() },
            )
        }
    }
}

@Composable
internal fun MediaResourceImageRenderingVisualTestCase(casePrefix: String) {
    ImageGalleryWithTargetSize { targetWidthPx, targetHeightPx ->
        WithImageDecodeSettings(useNativeDma = false) {
            val resId = remember { renderingVisualMediaResourceId() }
            if (resId <= 0) {
                Box(Modifier.fillMaxSize().background(Color(0xFF101418)))
                return@WithImageDecodeSettings
            }
            val images = mutableListOf<OhosPainterResource>()
            repeat(IMAGE_GALLERY_ITEM_COUNT) {
                images += rememberOhosPainterResource(
                    resId = resId,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    contentScale = ContentScale.Crop,
                )
            }
            ResourceImageGallery(images)
            ReportImageVisualResult(
                casePrefix = casePrefix,
                marker = "media_resource_handle_image_ready",
                ready = images.all { it.isReadyForRenderer() },
            )
        }
    }
}

@Composable
private fun WithImageDecodeSettings(
    useNativeDma: Boolean,
    content: @Composable () -> Unit,
) {
    val originalDmaSetting = remember { OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable }
    val originalTargetSizeSetting = remember { OhosImageLoadConfig.enableTargetSizeDecodeExperimental }
    val configReady = remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable = useNativeDma
        OhosImageLoadConfig.enableTargetSizeDecodeExperimental = true
        configReady.value = true
        onDispose {
            OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable = originalDmaSetting
            OhosImageLoadConfig.enableTargetSizeDecodeExperimental = originalTargetSizeSetting
        }
    }
    if (!configReady.value) {
        Box(Modifier.fillMaxSize())
        return
    }
    content()
}

@Composable
private fun ImageBitmapGallery(images: List<ImageBitmap>) {
    ImageGalleryGrid {
        images.forEach { image ->
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ResourceImageGallery(images: List<OhosPainterResource>) {
    ImageGalleryGrid {
        images.forEach { image ->
            Image(
                painter = image.painter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = image.modifier.then(Modifier.fillMaxSize()),
            )
        }
    }
}

@Composable
private fun ImageGalleryWithTargetSize(content: @Composable (Int, Int) -> Unit) {
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val paddingPx = with(density) { IMAGE_GALLERY_PADDING_DP.dp.roundToPx() }
        val spacingPx = with(density) { IMAGE_GALLERY_SPACING_DP.dp.roundToPx() }
        val contentWidth = (constraints.maxWidth - paddingPx * 2).coerceAtLeast(0)
        val contentHeight = (constraints.maxHeight - paddingPx * 2).coerceAtLeast(0)
        val cellWidth =
            ((contentWidth - spacingPx * (IMAGE_GALLERY_COLUMNS - 1)) /
                IMAGE_GALLERY_COLUMNS).coerceAtLeast(1)
        val cellHeight =
            ((contentHeight - spacingPx * (IMAGE_GALLERY_ROWS - 1)) /
                IMAGE_GALLERY_ROWS).coerceAtLeast(1)
        content(cellWidth, cellHeight)
    }
}

@Composable
private fun ImageGalleryGrid(content: @Composable () -> Unit) {
    Layout(
        content = content,
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF101418))
            .padding(IMAGE_GALLERY_PADDING_DP.dp),
        measurePolicy = { measurables, constraints ->
            val spacingPx = IMAGE_GALLERY_SPACING_DP.dp.roundToPx()
            val cellWidth =
                ((constraints.maxWidth - spacingPx * (IMAGE_GALLERY_COLUMNS - 1)) /
                    IMAGE_GALLERY_COLUMNS).coerceAtLeast(0)
            val cellHeight =
                ((constraints.maxHeight - spacingPx * (IMAGE_GALLERY_ROWS - 1)) /
                    IMAGE_GALLERY_ROWS).coerceAtLeast(0)
            val placeables = measurables.map {
                it.measure(Constraints.fixed(cellWidth, cellHeight))
            }
            layout(constraints.maxWidth, constraints.maxHeight) {
                placeables.forEachIndexed { index, placeable ->
                    val column = index % IMAGE_GALLERY_COLUMNS
                    val row = index / IMAGE_GALLERY_COLUMNS
                    placeable.place(
                        x = column * (cellWidth + spacingPx),
                        y = row * (cellHeight + spacingPx),
                    )
                }
            }
        },
    )
}

@Composable
private fun ReportImageVisualResult(casePrefix: String, marker: String, ready: Boolean) {
    LaunchedEffect(casePrefix, marker, ready) {
        if (!ready) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        ohosRenderingVisualResult(casePrefix, marker)
        ohosRenderingVisualContentComposed(casePrefix)
    }
}

private fun ImageBitmap?.isReadyForRenderer(): Boolean =
    this != null && width > 0 && height > 0

private fun OhosPainterResource.isReadyForRenderer(): Boolean =
    !isLoading && painter.intrinsicSize.width > 0f && painter.intrinsicSize.height > 0f

private const val IMAGE_GALLERY_PADDING_DP = 8
private const val IMAGE_GALLERY_COLUMNS = 3
private const val IMAGE_GALLERY_ROWS = 2
private const val IMAGE_GALLERY_ITEM_COUNT = IMAGE_GALLERY_COLUMNS * IMAGE_GALLERY_ROWS
private const val IMAGE_GALLERY_SPACING_DP = 4

@Composable
internal fun SkiaParallelSingleInstanceRenderingVisualTestCase(casePrefix: String) {
    val completedFrames = remember { mutableIntStateOf(0) }
    val drainCompleted = remember { mutableStateOf(false) }

    LaunchedEffect(casePrefix) {
        repeat(SKIA_PARALLEL_SINGLE_INSTANCE_FRAME_COUNT) { index ->
            withFrameNanos { }
            completedFrames.intValue = index + 1
        }
        repeat(SKIA_PARALLEL_SINGLE_INSTANCE_DRAIN_FRAME_COUNT) {
            withFrameNanos { }
        }
        drainCompleted.value = true
    }

    if (drainCompleted.value) {
        ComposeVisualMarker(casePrefix)
    }
    val paletteOffset = if (completedFrames.intValue == SKIA_PARALLEL_SINGLE_INSTANCE_FRAME_COUNT) {
        0
    } else {
        completedFrames.intValue % (COLOR_BLOCK_COLORS.size - 1) + 1
    }
    ColorBlocksContent(paletteOffset)
}

@Composable
private fun ColorBlocksContent(paletteOffset: Int = 0) {
    Layout(
        content = {
            repeat(COLOR_BLOCK_COLORS.size) { index ->
                Box(Modifier.background(COLOR_BLOCK_COLORS[(index + paletteOffset) % COLOR_BLOCK_COLORS.size]))
            }
        },
        measurePolicy = { measurables, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val leftWidth = width / 2
            val rightWidth = width - leftWidth
            val topHeight = height / 2
            val bottomHeight = height - topHeight
            val placeables = listOf(
                measurables[0].measure(Constraints.fixed(leftWidth, topHeight)),
                measurables[1].measure(Constraints.fixed(rightWidth, topHeight)),
                measurables[2].measure(Constraints.fixed(leftWidth, bottomHeight)),
                measurables[3].measure(Constraints.fixed(rightWidth, bottomHeight))
            )
            layout(width, height) {
                placeables[0].place(0, 0)
                placeables[1].place(leftWidth, 0)
                placeables[2].place(0, topHeight)
                placeables[3].place(leftWidth, topHeight)
            }
        }
    )
}

private const val SKIA_PARALLEL_SINGLE_INSTANCE_FRAME_COUNT = 4
private const val SKIA_PARALLEL_SINGLE_INSTANCE_DRAIN_FRAME_COUNT = 2
private val COLOR_BLOCK_COLORS = listOf(
    Color(0xFF1F6FEB),
    Color(0xFF2E7D32),
    Color(0xFFB3261E),
    Color(0xFFFFD33D),
)

@Composable
internal fun UpstreamBoxRenderingVisualTestCase(casePrefix: String, fraction: Float) {
    ComposeVisualMarker(casePrefix)

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.White)) {
        val edge = minOf(maxWidth, maxHeight) * fraction
        Box(Modifier.size(edge).background(Color.Blue))
    }
}

@Composable
internal fun UpstreamCanvasTranslatedRenderingVisualTestCase(casePrefix: String) {
    ComposeVisualMarker(casePrefix)

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.White)) {
        val unit = minOf(maxWidth, maxHeight)
        Canvas(
            Modifier
                .size(unit * 0.5f)
                .offset(x = unit * 0.25f, y = unit * 0.25f)
        ) {
            drawRect(
                color = Color.Red,
                topLeft = Offset(size.width * 0.25f, 0f),
                size = Size(size.width * 0.5f, size.height * 0.5f)
            )
        }
    }
}

@Composable
internal fun UpstreamCanvasClippedRenderingVisualTestCase(casePrefix: String) {
    ComposeVisualMarker(casePrefix)

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.White)) {
        val unit = minOf(maxWidth, maxHeight)
        Canvas(
            Modifier
                .size(width = unit * 0.5f, height = maxHeight)
                .background(Color(0xFFE0E0E0))
                .clipToBounds()
        ) {
            drawRect(
                color = Color.Red,
                topLeft = Offset(size.width * 0.75f, size.width * 0.5f),
                size = Size(size.width * 0.25f, size.width)
            )
        }
    }
}

@Composable
internal fun UpstreamLayoutRenderingVisualTestCase(casePrefix: String, offsetFraction: Float) {
    ComposeVisualMarker(casePrefix)

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.White)) {
        val unit = minOf(maxWidth, maxHeight) * 0.25f
        Row(Modifier.offset(x = unit, y = unit).height(unit * 2f)) {
            Layout(
                content = {
                    Box(Modifier.fillMaxSize().background(Color.Green))
                },
                modifier = Modifier.size(width = unit * 2f, height = unit * 2f)
            ) { measurables, constraints ->
                val width = (constraints.maxWidth * 0.5f).toInt().coerceAtLeast(1)
                val placeables = measurables.map {
                    it.measure(Constraints.fixed(width, constraints.maxHeight))
                }
                val childOffset = (width * offsetFraction).toInt()
                layout(width, constraints.maxHeight) {
                    placeables.forEach { it.place(childOffset, 0) }
                }
            }

            Box(Modifier.background(Color.Red).size(width = unit, height = unit * 2f))
        }
    }
}

@Composable
internal fun UpstreamLayerOffsetRenderingVisualTestCase(casePrefix: String) {
    ComposeVisualMarker(casePrefix)

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.White)) {
        val unit = minOf(maxWidth, maxHeight) * 0.25f
        Box(
            Modifier
                .offset(x = unit)
                .graphicsLayer(translationX = 0f)
        ) {
            Box(Modifier.background(Color.Green).size(unit))
        }
    }
}

@Composable
internal fun UpstreamLazyColumnRenderingVisualTestCase(casePrefix: String, firstVisibleItemIndex: Int) {
    ComposeVisualMarker(casePrefix)

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.White)) {
        val unit = minOf(maxWidth, maxHeight) * 0.18f
        val state = rememberLazyListState(initialFirstVisibleItemIndex = firstVisibleItemIndex)
        LazyColumn(
            state = state,
            modifier = Modifier
                .size(width = unit * 1.5f, height = unit * 3f)
                .background(Color(0xFFE0E0E0))
        ) {
            items(listOf(Color.Red, Color.Green, Color.Blue, Color.Black, Color.Gray)) { color ->
                Box(Modifier.size(width = unit * 1.5f, height = unit).background(color))
            }
        }
    }
}

@Composable
internal fun UpstreamGraphicsLayerAlphaRenderingVisualTestCase(casePrefix: String) {
    ComposeVisualMarker(casePrefix)

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.White)) {
        val unit = minOf(maxWidth, maxHeight) * 0.5f
        Box(Modifier.size(unit).background(Color.Black)) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer(alpha = 0.5f)
                    .background(Color.Blue)
            )
        }
    }
}

@Composable
internal fun UpstreamGraphicsLayerClipRenderingVisualTestCase(casePrefix: String) {
    ComposeVisualMarker(casePrefix)

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.White)) {
        val unit = minOf(maxWidth, maxHeight) * 0.5f
        Box(
            Modifier
                .size(unit)
                .background(Color(0xFFE0E0E0))
                .graphicsLayer(clip = true)
        ) {
            Box(
                Modifier
                    .offset(x = unit * 0.45f, y = unit * 0.45f)
                    .size(unit)
                    .background(Color.Red)
            )
        }
    }
}

@Composable
internal fun UpstreamGraphicsLayerRotationRenderingVisualTestCase(casePrefix: String) {
    ComposeVisualMarker(casePrefix)

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.White)) {
        val unit = minOf(maxWidth, maxHeight) * 0.38f
        Box(
            Modifier
                .size(unit)
                .graphicsLayer(rotationZ = 45f)
                .background(Color.Green)
        )
    }
}

@Composable
private fun ComposeVisualMarker(casePrefix: String) {
    SideEffect {
        ohosRenderingVisualContentComposed(casePrefix)
    }
}

private fun RenderingVisualViewport.sizeIn(width: Int, height: Int): Pair<Int, Int> {
    val boundedWidth = width.coerceAtLeast(1)
    val boundedHeight = height.coerceAtLeast(1)
    val targetWidth = boundedWidth * widthPercent.coerceIn(1, 100) / 100
    val targetHeight = boundedHeight * heightPercent.coerceIn(1, 100) / 100
    return targetWidth.coerceIn(minWidth.coerceAtMost(boundedWidth), boundedWidth) to
        targetHeight.coerceIn(minHeight.coerceAtMost(boundedHeight), boundedHeight)
}

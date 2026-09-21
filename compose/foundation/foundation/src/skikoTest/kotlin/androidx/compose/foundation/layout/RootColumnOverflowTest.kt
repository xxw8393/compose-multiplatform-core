/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(InternalComposeUiApi::class, ExperimentalTestApi::class)

package androidx.compose.foundation.layout

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollable2DState
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.gestures.scrollable2D
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.RootColumnOverflowReporter
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Layout-level behavior tests for root Column overflow reporting through
 * [RootColumnOverflowReporter]. Each test drives a real composition on the skiko test scene with a
 * 100x100 viewport and observes the reporter's scale/reset callbacks.
 */
class RootColumnOverflowTest {

    @Test
    fun rootColumnOverflow_scalesOrdinaryColumn() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            try {
                setContent {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.height(60.dp))
                        Box(Modifier.height(60.dp))
                        Box(Modifier.height(10.dp))
                    }
                }
                runOnIdle { assertScaledOnce(log) }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_excludesVerticalScrollDescendant() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            try {
                setContent {
                    Column(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxHeight().verticalScroll(rememberScrollState())) {
                            Box(Modifier.height(200.dp))
                        }
                        Box(Modifier.height(20.dp))
                    }
                }
                runOnIdle {
                    assertTrue(
                        log.scales.isEmpty(),
                        "A vertical scrollable descendant must exempt the page from scaling",
                    )
                    assertEquals(0, log.resets, "No reset expected without any scale")
                }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_excludesLazyColumnDescendant() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            try {
                setContent {
                    Column(Modifier.fillMaxSize()) {
                        LazyColumn(Modifier.fillMaxHeight()) {
                            items(count = 4) { Box(Modifier.height(60.dp)) }
                        }
                        Box(Modifier.height(20.dp))
                    }
                }
                runOnIdle {
                    assertTrue(
                        log.scales.isEmpty(),
                        "A LazyColumn descendant must exempt the page from scaling",
                    )
                    assertEquals(0, log.resets, "No reset expected without any scale")
                }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_horizontalScrollStillScales() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            try {
                setContent {
                    Column(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxHeight().horizontalScroll(rememberScrollState())) {
                            Box(Modifier.width(200.dp).height(200.dp))
                        }
                        Box(Modifier.height(20.dp))
                    }
                }
                runOnIdle { assertScaledOnce(log) }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_disabledVerticalScrollReentersScaling() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            var enabled by mutableStateOf(true)
            try {
                setContent {
                    Column(Modifier.fillMaxSize()) {
                        Column(
                            Modifier.fillMaxHeight()
                                .verticalScroll(rememberScrollState(), enabled = enabled)
                        ) {
                            Box(Modifier.height(200.dp))
                        }
                        Box(Modifier.height(20.dp))
                    }
                }
                runOnIdle {
                    assertTrue(
                        log.scales.isEmpty(),
                        "Enabled vertical scroll must exempt the page from scaling",
                    )
                    assertEquals(0, log.resets, "No reset expected without any scale")
                }
                runOnIdle { enabled = false }
                // Locks the true -> false precise measurement invalidation path: once the
                // scrollable turns off, the root Column overflow must be reported again.
                runOnIdle { assertScaledOnce(log) }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_policyUpdateKeepsHandle() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            var arrangement by mutableStateOf<Arrangement.Vertical>(Arrangement.Top)
            try {
                setContent {
                    Column(Modifier.fillMaxSize(), verticalArrangement = arrangement) {
                        Box(Modifier.height(60.dp))
                        Box(Modifier.height(60.dp))
                        Box(Modifier.height(10.dp))
                    }
                }
                runOnIdle { assertScaledOnce(log) }
                runOnIdle { arrangement = Arrangement.Bottom }
                runOnIdle {
                    assertEquals(
                        1,
                        log.scales.size,
                        "Arrangement change must reuse the overflow handle, got ${log.scales}",
                    )
                    assertEquals(0, log.resets, "Arrangement change must not reset the scale")
                }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_disposeResetsScale() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            var show by mutableStateOf(true)
            try {
                setContent {
                    if (show) {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.height(60.dp))
                            Box(Modifier.height(60.dp))
                            Box(Modifier.height(10.dp))
                        }
                    } else {
                        Box(Modifier.fillMaxSize())
                    }
                }
                runOnIdle { assertScaledOnce(log) }
                runOnIdle { show = false }
                runOnIdle {
                    assertEquals(1, log.scales.size, "No extra scale expected after dispose")
                    assertEquals(1, log.resets, "Disposing the root Column must reset the scale")
                }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_sameChainRawScrollAttachAndRemove() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            var includeScroll by mutableStateOf(false)
            try {
                setContent {
                    val state = rememberScrollableState { it }
                    val scroll =
                        if (includeScroll) Modifier.scrollable(state, Orientation.Vertical)
                        else Modifier
                    Column(Modifier.fillMaxSize().then(scroll)) { OverflowingContent130() }
                }
                runOnIdle { assertScaledOnce(log) }
                runOnIdle { includeScroll = true }
                runOnIdle {
                    assertEquals(1, log.scales.size, "Attaching a scroll must reset, not rescale")
                    assertEquals(1, log.resets, "Attaching a scroll must reset the scale")
                }
                runOnIdle { includeScroll = false }
                runOnIdle {
                    assertEquals(2, log.scales.size, "Removing the scroll must re-report overflow")
                    assertMinimumScale(log.scales.last())
                    assertEquals(1, log.resets, "Removing the scroll must not reset again")
                }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_tracksVerticalScrollAncestor() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            var enabled by mutableStateOf(true)
            try {
                setContent {
                    val state = rememberScrollableState { it }
                    Box(
                        Modifier.fillMaxSize()
                            .scrollable(state, Orientation.Vertical, enabled = enabled)
                    ) {
                        Column(Modifier.fillMaxSize()) { OverflowingContent130() }
                    }
                }
                runOnIdle {
                    assertTrue(
                        log.scales.isEmpty(),
                        "An enabled vertical scroll ancestor must exempt the page from scaling",
                    )
                    assertEquals(0, log.resets, "No reset expected without any scale")
                }
                runOnIdle { enabled = false }
                runOnIdle { assertScaledOnce(log) }
                runOnIdle { enabled = true }
                runOnIdle {
                    assertEquals(
                        1,
                        log.scales.size,
                        "Re-enabling the scroll must reset, not rescale",
                    )
                    assertEquals(1, log.resets, "Re-enabling the scroll must reset the scale")
                }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_orientationOnlyUpdateChangesExclusion() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            var orientation by mutableStateOf(Orientation.Horizontal)
            try {
                setContent {
                    val state = rememberScrollableState { it }
                    Column(
                        Modifier.fillMaxSize()
                            .scrollable(state, orientation = orientation, enabled = true)
                    ) {
                        OverflowingContent130()
                    }
                }
                runOnIdle { assertScaledOnce(log) }
                runOnIdle { orientation = Orientation.Vertical }
                runOnIdle {
                    assertEquals(
                        1,
                        log.scales.size,
                        "Switching to vertical scroll must reset, not rescale",
                    )
                    assertEquals(1, log.resets, "Switching to vertical scroll must reset the scale")
                }
                runOnIdle { orientation = Orientation.Horizontal }
                runOnIdle {
                    assertEquals(
                        2,
                        log.scales.size,
                        "Switching back to horizontal must re-report overflow",
                    )
                    assertMinimumScale(log.scales.last())
                    assertEquals(1, log.resets, "Switching back to horizontal must not reset again")
                }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_lastOfTwoVerticalScrollsControlsReentry() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            var firstEnabled by mutableStateOf(true)
            var secondEnabled by mutableStateOf(true)
            try {
                setContent {
                    val state1 = rememberScrollableState { it }
                    val state2 = rememberScrollableState { it }
                    Column(Modifier.fillMaxSize()) {
                        Box(
                            Modifier.height(1.dp)
                                .scrollable(state1, Orientation.Vertical, enabled = firstEnabled)
                        )
                        Box(
                            Modifier.height(1.dp)
                                .scrollable(state2, Orientation.Vertical, enabled = secondEnabled)
                        )
                        OverflowingContent130()
                    }
                }
                runOnIdle {
                    assertTrue(
                        log.scales.isEmpty(),
                        "Two enabled vertical scrolls must exempt the page from scaling",
                    )
                    assertEquals(0, log.resets, "No reset expected without any scale")
                }
                runOnIdle { firstEnabled = false }
                runOnIdle {
                    assertTrue(
                        log.scales.isEmpty(),
                        "A remaining active vertical scroll must keep the page exempt from scaling",
                    )
                    assertEquals(0, log.resets, "No reset expected while a scroll remains enabled")
                }
                runOnIdle { secondEnabled = false }
                runOnIdle { assertScaledOnce(log) }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_scrollable2DTracksEnabledState() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            log.install()
            var enabled by mutableStateOf(true)
            try {
                setContent {
                    val state = rememberScrollable2DState { it }
                    Column(Modifier.fillMaxSize().scrollable2D(state, enabled = enabled)) {
                        OverflowingContent130()
                    }
                }
                runOnIdle {
                    assertTrue(
                        log.scales.isEmpty(),
                        "An enabled 2D scroll must exempt the page from scaling",
                    )
                    assertEquals(0, log.resets, "No reset expected without any scale")
                }
                runOnIdle { enabled = false }
                runOnIdle { assertScaledOnce(log) }
                runOnIdle { enabled = true }
                runOnIdle {
                    assertEquals(
                        1,
                        log.scales.size,
                        "Re-enabling the 2D scroll must reset, not rescale",
                    )
                    assertEquals(1, log.resets, "Re-enabling the 2D scroll must reset the scale")
                }
            } finally {
                log.clear()
            }
        }

    @Test
    fun rootColumnOverflow_scrollActivationBatchesTwoColumnRequests() =
        runSkikoComposeUiTest(size = Size(100f, 100f)) {
            val log = ReporterLog()
            val handle85 = RootColumnOverflowReporter.createRootColumnOverflowColumnNode()
            val handle91 = RootColumnOverflowReporter.createRootColumnOverflowColumnNode()
            val element85 = TestNodeElement(handle85)
            val element91 = TestNodeElement(handle91)
            var scrollEnabled by mutableStateOf(false)
            log.install()
            try {
                setContent {
                    val state = rememberScrollableState { it }
                    Row(
                        Modifier.fillMaxSize()
                            .scrollable(state, Orientation.Vertical, enabled = scrollEnabled)
                    ) {
                        Box(Modifier.weight(1f).fillMaxHeight().then(element85))
                        Box(Modifier.weight(1f).fillMaxHeight().then(element91))
                    }
                }
                runOnIdle {
                    RootColumnOverflowReporter.reportOverflow(handle85, 130, 100)
                    RootColumnOverflowReporter.reportOverflow(handle91, 110, 100)
                    assertEquals(1, log.scales.size)
                    assertMinimumScale(log.scales.single())
                    assertEquals(0, log.resets)
                }
                runOnIdle { scrollEnabled = true }
                runOnIdle {
                    assertTrue(RootColumnOverflowReporter.hasVerticalScrollableContainer(handle85))
                    assertTrue(RootColumnOverflowReporter.hasVerticalScrollableContainer(handle91))
                    assertEquals(
                        1,
                        log.scales.size,
                        "Batch removal must not emit an intermediate ~0.91 scale",
                    )
                    assertEquals(1, log.resets, "Batch removal must emit one reset")
                }
            } finally {
                log.clear()
                RootColumnOverflowReporter.disposeColumn(handle85)
                RootColumnOverflowReporter.disposeColumn(handle91)
            }
        }

    // ---- Helpers ----

    private data class TestNodeElement(val fixedNode: Modifier.Node) :
        ModifierNodeElement<Modifier.Node>() {
        override fun create(): Modifier.Node = fixedNode

        override fun update(node: Modifier.Node) = Unit
    }

    private class ReporterLog {
        val owner = Any()
        val scales = mutableListOf<Float>()
        var resets = 0

        fun install() {
            RootColumnOverflowReporter.reset()
            RootColumnOverflowReporter.setCallbacks(
                owner = owner,
                onScaleRequest = { scale -> scales.add(scale) },
                onResetRequest = { resets++ },
            )
            RootColumnOverflowReporter.updateViewportHeight(100)
        }

        fun clear() {
            RootColumnOverflowReporter.clearCallbacks(owner)
        }
    }

    private fun assertScaledOnce(log: ReporterLog) {
        assertEquals(1, log.scales.size, "Expected exactly one scale request, got ${log.scales}")
        val scale = log.scales[0]
        assertMinimumScale(scale)
        assertEquals(0, log.resets, "No reset expected while the overflow persists")
    }

    private fun assertMinimumScale(scale: Float) {
        assertTrue(scale in 0.85f..0.86f, "Scale $scale must clamp to the 0.85 minimum range")
    }

    @Composable
    private fun OverflowingContent130() {
        Box(Modifier.height(60.dp))
        Box(Modifier.height(60.dp))
        Box(Modifier.height(10.dp))
    }
}

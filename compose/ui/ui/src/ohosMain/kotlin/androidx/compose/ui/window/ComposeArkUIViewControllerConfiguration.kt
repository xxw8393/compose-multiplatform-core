/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.window

import androidx.compose.runtime.ExperimentalComposeApi
import androidx.compose.ui.graphics.layer.DefaultOffscreenSurfacePool
import androidx.compose.ui.platform.FrameMetricsSamplingConfig
import androidx.compose.ui.platform.FrameMetricsUploader
import androidx.compose.ui.platform.OhosGcCoordinator
import androidx.compose.ui.platform.SlowFrameThresholdMode
//import androidx.compose.ui.scene.MultiLayerComposeScene
//import androidx.compose.ui.scene.SingleLayerComposeScene

/**
 * ComposeArkViewController The configuration class of the, responsible for configuring CompositeArkViewController and accepting some information from it ComposeArkViewController
 *
 * @author gavinbaoliu
 * @since 2024/5/9
 */
class ComposeArkUIViewControllerConfiguration {

    /**
     * Do you use platform-based Layer
     *
     * If true, use [SingleLayerComposeScene] Build Scenes, call platformization capabilities to build new ones Layer
     * If false, use [MultiLayerComposeScene] Build Scene with multi-layer capabilities built in
     */
    @ExperimentalComposeApi
    internal var platformLayers: Boolean = false

    /**
     * Suppress memory reclamation
     */
    @ExperimentalComposeApi
    var internalStartGCSuppressor: () -> Unit = { OhosGcCoordinator.startSuppress() }

    /**
     * Unsuppress Memory Reclamation
     */
    @ExperimentalComposeApi
    var internalStopGCSuppressor: () -> Unit = { OhosGcCoordinator.stopSuppress() }

    /**
     * Set a unique identifier for the controller, used for log differentiation and multi-instance management.
     *
     * Left blank by default. [OhosComposeControllerIdAllocator] assigns it when
     * [ComposeArkUIViewContainer] initializes: `Compose_0`, `Compose_1`, and so on.
     * The value increments inside the process. The first id stays `Compose_0`.
     * A caller may set an unused id of the form `Compose_<n>`.
     * An explicit id that is illegal, or already held by a live instance, is ignored.
     * The same process-level allocator then creates the real id and writes it back here.
     */
    var id: String = ""

    /** Immutable for the lifetime of the controller. Fusion supports both optimized modes. */
    var animationMode: androidx.compose.ui.graphics.CmpAnimationMode =
        androidx.compose.ui.graphics.CmpAnimationMode.Official

    /**
     * Whether to enable offscreen layer snapshot cache for this instance (OHOS).
     * When true, [CompositingStrategy.Offscreen] layers may reuse cached snapshots to reduce redraw cost.
     * When false, offscreen layers always re-render each frame (e.g. for video player instances).
     * Default: false (opt-in; align with [OhosImageCache] L2 default off).
     *
    * Only applies to Skia (self-render) mode; ignored when fusion renderer mode is active.
     */
    var offscreenCacheEnabled: Boolean = false

    /**
     * - This budget controls the total number of strong references held for "render result snapshot (Skia Image snapshot) reuse".
     * - Does not manage GPU textures/FBO IDs; does not implement a unified texture pool.
     * Unit: bytes. When [offscreenCacheEnabled] is true and this is 0, [resolvedOffscreenSnapshotBudgetBytes]
     * applies [DEFAULT_OFFSCREEN_SNAPSHOT_BUDGET_WHEN_ENABLED] (8 MiB).
     *
    * Only applies to Skia (self-render) mode; ignored when fusion renderer mode is active.
     */
    var offscreenSnapshotBudgetBytes: Long = 0L

    /**
     * Automatically instrument this controller lifecycle with [androidx.compose.ui.platform.FrameMetricsTraceEffect].
     * Default disabled to avoid changing existing data volume unexpectedly.
     */
    var enableFrameMetricsAutoTrace: Boolean = false

    /**
     * When [enableFrameMetricsAutoTrace] is true, also enable [androidx.compose.ui.platform.FrameComposePhaseMetrics]
     * for the trace window (`frame_pipe_compose_*` in upload diagnostics). Default false (extra per-frame CPU).
     */
    var enableComposePhaseMetricsWithAutoTrace: Boolean = false

    /**
     * Optional uploader used by auto-trace mode. If null, metrics are collected but not uploaded.
     */
    var frameMetricsUploader: FrameMetricsUploader? = null

    /**
     * Sampling strategy for auto-trace uploads.
     */
    var frameMetricsSampling: FrameMetricsSamplingConfig = FrameMetricsSamplingConfig()

    /**
     * Slow-frame threshold mode for auto-trace.
     */
    var frameMetricsSlowFrameThresholdMode: SlowFrameThresholdMode = SlowFrameThresholdMode.RefreshRateAware

    /**
     * Trace name prefix used by auto-trace. Final format: "{prefix}:{controllerId}".
     */
    var frameMetricsTraceNamePrefix: String = "compose_screen"

    /**
     * Extra attributes attached to auto-trace upload payload.
     */
    var frameMetricsCustomAttributesProvider: () -> Map<String, String> = { emptyMap() }

    /**
     * When true, end of a screen trace with adaptive [androidx.compose.ui.platform.FrameMetricsSnapshot.droppedFrameCount] &gt; 0
     * invokes [androidx.compose.ui.platform.OhosPerformanceRadarReporter.reportIfDropped] (log when trace off; skip when trace on).
     * Does not send `FRAME_DROP` HiAppEvent. Ignored when [enableFrameMetricsAutoTrace] is false.
     */
    var enableFrameMetricsPerformanceRadarOnDropped: Boolean = true

    /**
     * OHOS offscreen Surface pool: maximum number of pooled surfaces.
     * When full, LRU eviction frees space for newly returned surfaces.
     * Default from [DefaultOffscreenSurfacePool.Defaults] (single source of truth).
     */
    var offscreenSurfacePoolMaxEntries: Int = DefaultOffscreenSurfacePool.Defaults.maxEntries

    /**
     * OHOS offscreen Surface pool: maximum total pixels (width * height summed) across all pooled surfaces.
     * 0 = unlimited. Default from [DefaultOffscreenSurfacePool.Defaults].
     */
    var offscreenSurfacePoolMaxTotalPixels: Long = DefaultOffscreenSurfacePool.Defaults.maxTotalPixels

    /** Effective snapshot budget when offscreen cache is enabled. */
    internal fun resolvedOffscreenSnapshotBudgetBytes(): Long {
        if (!offscreenCacheEnabled) return 0L
        return offscreenSnapshotBudgetBytes.takeIf { it > 0L }
            ?: DEFAULT_OFFSCREEN_SNAPSHOT_BUDGET_WHEN_ENABLED
    }

    internal companion object {
        private const val DEFAULT_OFFSCREEN_SNAPSHOT_BUDGET_WHEN_ENABLED = 8L * 1024 * 1024
    }

    /**
     * If set to true, Compose renders on a dedicated render thread when possible.
     *
     * This API is intended as a fallback switch in case there are issues with parallel rendering.
     * Changing this setting outside of the `configure` argument scope has no effect.
     *
     * Parallel rendering currently applies only to the Skia self-render backend on OHOS.
     */
    var skiaParallelRendering: Boolean = false
}

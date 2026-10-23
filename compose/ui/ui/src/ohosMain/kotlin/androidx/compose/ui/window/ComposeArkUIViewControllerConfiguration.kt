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
 * ComposeArkViewController 的配置类，负责配置 ComposeArkViewController 以及从其中接受一些信息
 *
 * @author gavinbaoliu
 * @since 2024/5/9
 */
class ComposeArkUIViewControllerConfiguration {

    /**
     * 是否使用平台化的 Layer
     *
     * 如果为 true 则使用 [SingleLayerComposeScene] 构建 Scene，调用平台化能力构建新的 Layer
     * 如果为 false 则使用 [MultiLayerComposeScene] 构建 Scene，其内部实现了多 Layer 的能力
     */
    @ExperimentalComposeApi
    internal var platformLayers: Boolean = false

    /**
     * 抑制内存回收
     */
    @ExperimentalComposeApi
    var internalStartGCSuppressor: () -> Unit = { OhosGcCoordinator.startSuppress() }

    /**
     * 取消抑制内存回收
     */
    @ExperimentalComposeApi
    var internalStopGCSuppressor: () -> Unit = { OhosGcCoordinator.stopSuppress() }

    /**
     * Set a unique identifier for the controller, used for log differentiation and multi-instance management.
     *
     * 默认留空：在 [ComposeArkUIViewContainer] 初始化时由 [OhosComposeControllerIdAllocator] 分配
     * `` Compose_0 ``、`` Compose_1 ``、…（进程内单调递增，与先前「默认首实例 Compose_0」兼容）。
     * 也可显式设置未占用的规范 id `` Compose_<n> ``。非法或已被存活实例占用的显式 id 会被忽略，框架改用
     * 同一个进程级自增分配器生成实际 id，并将结果回写到本配置。
     */
    var id: String = ""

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

/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.graphics.layer

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.kLog

/**
 * Process-wide offscreen snapshot cache installed by the first [ComposeArkUIViewContainer].
 * Released when the last controller instance disappears so budget / Surface pool do not leak across pages.
 */
@OptIn(InternalComposeUiApi::class, InternalComposeApi::class)
internal object OhosOffscreenGlobalCache {
    private const val DEFAULT_SNAPSHOT_BUDGET_BYTES = 8L * 1024 * 1024

    /**
     * Installs process-wide offscreen snapshot cache when [offscreenCacheEnabled] and not already present.
     * [budgetBytes] 0 means keep existing budget or apply [DEFAULT_SNAPSHOT_BUDGET_BYTES] on first install.
     */
    fun installIfNeeded(offscreenCacheEnabled: Boolean, budgetBytes: Long) {
        if (budgetBytes > 0L) {
            OhosOffscreenSnapshotBudget.maxSizeBytes = budgetBytes
        }
        if (!offscreenCacheEnabled || LayerSnapshotCacheHolder.cache != null) return
        LayerSnapshotCacheHolder.cache = OhosLayerSnapshotCache()
        if (LayerSnapshotCacheHolder.surfacePool == null) {
            LayerSnapshotCacheHolder.surfacePool = DefaultOffscreenSurfacePool()
        }
        if (OhosOffscreenSnapshotBudget.maxSizeBytes == 0L) {
            OhosOffscreenSnapshotBudget.maxSizeBytes = DEFAULT_SNAPSHOT_BUDGET_BYTES
        }
        LayerSnapshotCacheHolder.drainGraphicsLayerPools?.invoke(0f)
        kLog.i(
            "LayerSnapshotCache:",
            "installed OhosLayerSnapshotCache, budget=${OhosOffscreenSnapshotBudget.maxSizeBytes / (1024 * 1024)}MB"
        )
    }

    /** Drops stale GPU snapshots after Skia session generation changes; keeps cache installed. */
    fun clearSnapshotEntriesIfInstalled() {
        (LayerSnapshotCacheHolder.cache as? OhosLayerSnapshotCache)?.clearAll()
        LayerSnapshotCacheHolder.surfacePool?.drainPool(0f)
    }

    fun releaseIfInstalled() {
        val cache = LayerSnapshotCacheHolder.cache
        if (cache == null && LayerSnapshotCacheHolder.surfacePool == null &&
            OhosOffscreenSnapshotBudget.maxSizeBytes == 0L
        ) {
            return
        }
        (cache as? OhosLayerSnapshotCache)?.clearAll()
        LayerSnapshotCacheHolder.cache = null
        LayerSnapshotCacheHolder.surfacePool?.drainPool(0f)
        LayerSnapshotCacheHolder.surfacePool = null
        OhosOffscreenSnapshotBudget.maxSizeBytes = 0L
        kLog.i(
            "LayerSnapshotCache:",
            "released global offscreen cache (last Compose instance destroyed)"
        )
    }
}

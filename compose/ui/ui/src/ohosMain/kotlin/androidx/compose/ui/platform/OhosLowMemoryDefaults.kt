/*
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

package androidx.compose.ui.platform

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.layer.LayerSnapshotCacheHolder
import androidx.compose.ui.graphics.layer.OhosLayerSnapshotCache
import androidx.compose.ui.graphics.layer.OhosOffscreenSnapshotBudget

/**
 * OHOS default low-memory callback registration. Offscreen snapshot budget and Surface pool
 * are registered here via [LowMemoryMonitor.addCallback], consistent with [OhosImageCache],
 * font cache, etc.; no special built-in logic.
 */
@OptIn(InternalComposeApi::class)
internal object OhosLowMemoryDefaults {
    private val offscreenBudgetCallback = OnLowMemoryCallback { level, _ ->
        val budget = OhosOffscreenSnapshotBudget
        val cache = LayerSnapshotCacheHolder.cache as? OhosLayerSnapshotCache
        val current = budget.maxSizeBytes
        val beforeBytes = budget.currentSizeBytes
        val beforeEntries = budget.entryCount
        val beforeCacheEntries = cache?.entryCount ?: 0
        val newBudget = when (level) {
            LowMemoryLevel.Moderate -> (current / 2).coerceAtLeast(0)
            LowMemoryLevel.Low -> (current / 4).coerceAtLeast(0)
            LowMemoryLevel.Critical -> 0L
        }
        if (level == LowMemoryLevel.Critical) {
            cache?.clearAll()
        }
        kLog.i(
            "LowMemory: OhosOffscreenSnapshotBudget shrink level=${level.name} from=$current to=$newBudget"
        )
        budget.maxSizeBytes = newBudget
        val prunedCacheEntries = cache?.pruneReleasedEntries() ?: 0
        println(
            "ComposeLowMemory offscreen level=${level.name} " +
                "budget=$current->$newBudget bytes=$beforeBytes->${budget.currentSizeBytes} " +
                "budgetEntries=$beforeEntries->${budget.entryCount} " +
                "cacheEntries=$beforeCacheEntries->${cache?.entryCount ?: 0} " +
                "pruned=$prunedCacheEntries"
        )
    }

    private val paragraphIntrinsicsCallback = OnLowMemoryCallback { level, _ ->
        // 当内存紧绷（Low / Critical）时，清除底层 ui-text 与 foundation 段落测量缓存
        if (level == LowMemoryLevel.Low || level == LowMemoryLevel.Critical) {
            androidx.compose.ui.text.platform.TextPlatformLayoutCache.clear()
        }
    }

    private val localeCacheCallback = OnLowMemoryCallback { level, _ ->
        if (level == LowMemoryLevel.Low || level == LowMemoryLevel.Critical) {
            androidx.compose.ui.text.platform.OhosTextPlatformProviderRegistry
                .getTextPlatformProvider()
                ?.invalidatePlatformCaches()
        }
    }

    private val fontCacheCallback = OnLowMemoryCallback { level, _ ->
        androidx.compose.ui.text.platform.TextPlatformFontCache.clearGlobalTypefaceCache()
        if (level == LowMemoryLevel.Low || level == LowMemoryLevel.Critical) {
            androidx.compose.ui.text.platform.TextPlatformFontCache.clearFontLoadCaches()
        }
        kLog.i("LowMemory: TextPlatformFontCache trim level=${level.name}")
    }

    private val surfacePoolCallback = OnLowMemoryCallback { level, _ ->
        val retainRatio = when (level) {
            LowMemoryLevel.Moderate -> 0.5f
            LowMemoryLevel.Low -> 0.25f
            LowMemoryLevel.Critical -> 0f
        }
        LayerSnapshotCacheHolder.surfacePool?.drainPool(retainRatio)
        LayerSnapshotCacheHolder.drainGraphicsLayerPools?.invoke(retainRatio)
    }

    fun register() {
        LowMemoryMonitor.addCallback(offscreenBudgetCallback)
        LowMemoryMonitor.addCallback(paragraphIntrinsicsCallback)
        LowMemoryMonitor.addCallback(localeCacheCallback)
        LowMemoryMonitor.addCallback(fontCacheCallback)
        LowMemoryMonitor.addCallback(surfacePoolCallback)
        kLog.i("LowMemory: OhosLowMemoryDefaults registered default callbacks")
    }
}

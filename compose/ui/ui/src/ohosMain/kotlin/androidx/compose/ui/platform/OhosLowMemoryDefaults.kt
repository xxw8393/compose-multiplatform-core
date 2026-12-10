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
 * OHOS default low-memory callback registration. Offscreen snapshot budget and Surface pool are
 * registered here via [LowMemoryMonitor.addCallback], consistent with [OhosImageCache], font cache,
 * etc.; no special built-in logic.
 *
 * Every callback honours [OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch], so a
 * `System`-source dispatch stays gated by [OhosImageMemoryPolicy.systemLowMemoryReclaimEnabled]
 * while `Manual` / `Framework` / `Lifecycle` dispatches only need the master
 * [OhosImageMemoryPolicy.autoMemoryReclaimEnabled] gate.
 */
@OptIn(InternalComposeApi::class)
internal object OhosLowMemoryDefaults {
    /**
     * Snapshot budget before the first shrink. Keeps repeated low-memory events from dividing an
     * already-shrunk value again (which would ratchet the budget to zero). `-1` = not captured yet.
     */
    private var baselineOffscreenBudgetBytes: Long = -1L

    private val offscreenBudgetCallback = OnLowMemoryCallback { level, _ ->
        if (!OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()) return@OnLowMemoryCallback
        val budget = OhosOffscreenSnapshotBudget
        val cache = LayerSnapshotCacheHolder.cache as? OhosLayerSnapshotCache
        if (baselineOffscreenBudgetBytes < 0L) {
            baselineOffscreenBudgetBytes = budget.maxSizeBytes
        }
        val baseline = baselineOffscreenBudgetBytes
        if (baseline <= 0L) {
            kLog.d(
                "LowMemory: OhosOffscreenSnapshotBudget skip baseline=$baseline level=${level.name}"
            )
            return@OnLowMemoryCallback
        }
        val current = budget.maxSizeBytes
        val beforeBytes = budget.currentSizeBytes
        val beforeEntries = budget.entryCount
        val beforeCacheEntries = cache?.entryCount ?: 0
        val newBudget =
            when (level) {
                LowMemoryLevel.Moderate -> (baseline / 2).coerceAtLeast(0)
                LowMemoryLevel.Low -> (baseline / 4).coerceAtLeast(0)
                LowMemoryLevel.Critical -> 0L
            }
        if (level == LowMemoryLevel.Critical) {
            cache?.clearAll()
        }
        kLog.i(
            "LowMemory: OhosOffscreenSnapshotBudget shrink level=${level.name} baseline=$baseline from=$current to=$newBudget"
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

    /**
     * Restores the snapshot budget captured by [offscreenBudgetCallback] (page show / pressure
     * off).
     */
    fun restoreOffscreenBudget() {
        val baseline = baselineOffscreenBudgetBytes
        if (baseline > 0L) {
            kLog.i("LowMemory: OhosOffscreenSnapshotBudget restore baseline=$baseline")
            OhosOffscreenSnapshotBudget.maxSizeBytes = baseline
        }
    }

    private val paragraphIntrinsicsCallback = OnLowMemoryCallback { level, _ ->
        if (!OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()) return@OnLowMemoryCallback
        // When memory is Low / Critical, clear the underlying ui-text and foundation paragraph
        // measurement cache.
        if (level == LowMemoryLevel.Low || level == LowMemoryLevel.Critical) {
            androidx.compose.ui.text.platform.TextPlatformLayoutCache.clear()
        }
    }

    private val localeCacheCallback = OnLowMemoryCallback { level, _ ->
        if (!OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()) return@OnLowMemoryCallback
        if (level == LowMemoryLevel.Low || level == LowMemoryLevel.Critical) {
            androidx.compose.ui.text.platform.OhosTextPlatformProviderRegistry
                .getTextPlatformProvider()
                ?.invalidatePlatformCaches()
        }
    }

    private val fontCacheCallback = OnLowMemoryCallback { level, _ ->
        if (!OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()) return@OnLowMemoryCallback
        when (level) {
            LowMemoryLevel.Low -> {
                // Live FontCaches (private or Shared A/B): hardTrim clears load + ParagraphCache
                // (clearFontLoad alone leaves FontCollection.paragraphCache sticky in jemalloc).
                androidx.compose.ui.text.platform.TextPlatformFontCache
                    .hardTrimAllForIdleOrPressure()
                kLog.i("LowMemory: TextPlatformFontCache hardTrim level=${level.name}")
            }
            LowMemoryLevel.Critical -> {
                androidx.compose.ui.text.platform.TextPlatformFontCache
                    .hardTrimAllForIdleOrPressure()
                kLog.i("LowMemory: TextPlatformFontCache hardTrim level=${level.name}")
                // Scheme C: cooldown-gated hard font reclaim, then a deferred Critical reshape so
                // the refill does not block the LowMemory callback stack / Ability foreground.
                if (OhosSkiaMemoryTrim.tryHardFontReclaim(reason = "lowmem_critical")) {
                    OhosTextSkiaReloadScheduler.markAfterCacheReclaim(
                        reason = "lowmem_critical",
                        severity = OhosTextSkiaReloadScheduler.Severity.Critical,
                    )
                } else {
                    kLog.i("LowMemory: hard font reclaim on cooldown (lowmem_critical)")
                }
            }
            LowMemoryLevel.Moderate -> {
                // Keep resolved typefaces on live FontCaches; still drop Skia paragraph nets.
                androidx.compose.ui.text.platform.TextPlatformFontCache.clearGlobalTypefaceCache()
                androidx.compose.ui.text.platform.TextPlatformFontCache.resetParagraphCaches()
                kLog.i(
                    "LowMemory: TextPlatformFontCache paragraph+globalTypeface level=${level.name}"
                )
            }
        }
    }

    private val surfacePoolCallback = OnLowMemoryCallback { level, _ ->
        if (!OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()) return@OnLowMemoryCallback
        val retainRatio =
            when (level) {
                LowMemoryLevel.Moderate -> 0.5f
                LowMemoryLevel.Low -> 0.25f
                LowMemoryLevel.Critical -> 0f
            }
        LayerSnapshotCacheHolder.surfacePool?.drainPool(retainRatio)
        LayerSnapshotCacheHolder.drainGraphicsLayerPools?.invoke(retainRatio)
    }

    /**
     * Foreground Moderate/Low: LRU-shrink the image L2 budget (and optionally drain native DMA
     * releases). Inactive sessions are handled separately by [OhosImageCache]'s own callback.
     */
    private val foregroundImageL2ShrinkCallback = OnLowMemoryCallback { level, foreground ->
        OhosImageMemoryPolicy.handleForegroundLowMemory(level, foreground)
    }

    fun register() {
        LowMemoryMonitor.addCallback(offscreenBudgetCallback)
        LowMemoryMonitor.addCallback(paragraphIntrinsicsCallback)
        LowMemoryMonitor.addCallback(localeCacheCallback)
        LowMemoryMonitor.addCallback(fontCacheCallback)
        LowMemoryMonitor.addCallback(surfacePoolCallback)
        LowMemoryMonitor.addCallback(foregroundImageL2ShrinkCallback)
        kLog.i("LowMemory: OhosLowMemoryDefaults registered default callbacks")
    }
}

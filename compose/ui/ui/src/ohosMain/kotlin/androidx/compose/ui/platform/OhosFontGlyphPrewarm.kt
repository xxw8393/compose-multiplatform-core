/*
 * Copyright 2026 Eazytec Co., Ltd.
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

package androidx.compose.ui.platform

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontFamily.Resolver
import androidx.compose.ui.text.font.OHOSResolveInterceptor
import androidx.compose.ui.text.font.preloadGlyphs
import androidx.compose.ui.text.platform.OhosAppLocaleHolder
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Background glyph prewarm after a [FontFamily.Resolver] is (re)created.
 *
 * Does **not** avoid `SkFontMgr_New_OHOS` / `buildRangeIndex` (skiko -99 process-shares that).
 * It only moves the first FreeType `onCharsToGlyphs` work off the layout/main thread so a second
 * Compose instance is less likely to hit `SkSemaphore` → `THREAD_BLOCK_6S`.
 *
 * Each [preloadGlyphs] still allocates Konan arrays / Skia buffers. With a shared FontMgr the
 * FreeType face is already warm after the first pass — re-running prewarm on every MultiInstance
 * resolver rebuild only inflates jemalloc (nativehook: SafeAlloc ← preloadGlyphs). Gate on
 * (fontWeightScale, locale): one successful prewarm per key until [invalidate] (FaceRec purge).
 *
 * [preloadGlyphs] may call [OHOSResolveInterceptor.interceptFontWeight] on [Dispatchers.Default].
 * Scale update / cache clear / compute+put share one lock on the interceptor so a late prewarm
 * cannot write a stale scaled weight after Main has already switched fontWeightScale.
 */
internal data class GlyphPrewarmKey(
    val fontWeightScale: Float,
    val localeTag: String,
)

/**
 * Whether a new background prewarm should run for [request].
 * Skip when the same key already completed or is in flight.
 */
internal fun shouldScheduleGlyphPrewarm(
    completed: GlyphPrewarmKey?,
    inFlight: GlyphPrewarmKey?,
    request: GlyphPrewarmKey,
): Boolean = request != completed && request != inFlight

internal object OhosFontGlyphPrewarm {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = platformLockObject()

    @Volatile private var completedKey: GlyphPrewarmKey? = null
    @Volatile private var inFlightKey: GlyphPrewarmKey? = null

    /**
     * Compact ASCII + common CJK sample. Keep short: cost is O(styles × chars) per family.
     */
    private const val SAMPLE =
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz" +
            "的一是不了人我在有他这为之大来以个中上们到说国和地也子时道出而要于就下得可你年生"

    fun schedule(resolver: Resolver) {
        val key =
            GlyphPrewarmKey(
                fontWeightScale = OHOSResolveInterceptor.fontWeightScale,
                localeTag = OhosAppLocaleHolder.localeState.value.toLanguageTag(),
            )
        synchronized(lock) {
            if (!shouldScheduleGlyphPrewarm(completedKey, inFlightKey, key)) {
                return
            }
            inFlightKey = key
        }
        scope.launch {
            val ok =
                runCatching {
                        resolver.preloadGlyphs(FontFamily.Default, SAMPLE)
                        resolver.preloadGlyphs(FontFamily.SansSerif, SAMPLE)
                    }
                    .isSuccess
            synchronized(lock) {
                if (inFlightKey == key) {
                    inFlightKey = null
                    // Only latch on success so a failed pass can retry on the next resolver.
                    if (ok) completedKey = key
                }
            }
        }
    }

    /**
     * After process-wide FreeType FaceRec purge the glyph mapping is cold again — allow the next
     * resolver to re-prewarm (avoids THREAD_BLOCK_6S on the next MultiInstance mount).
     */
    fun invalidate(reason: String = "") {
        synchronized(lock) {
            completedKey = null
            inFlightKey = null
        }
        if (reason.isNotEmpty()) {
            androidx.compose.ui.graphics.kLog.d(
                "OhosComposeMemory:",
                "OhosFontGlyphPrewarm.invalidate reason=$reason",
            )
        }
    }
}

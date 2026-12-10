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
import androidx.compose.ui.text.platform.TextPlatformFontCache
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Background glyph prewarm after a private [FontCache] is first materialized.
 *
 * Controllers [arm] their [FontFamily.Resolver] at composition time; [schedule] only runs when
 * [TextPlatformFontCache] notifies that a private FontCache was created (first text resolve).
 * Text-free pages never allocate FontCollection and never prewarm.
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
 *
 * Completion is keyed by [GlyphPrewarmFlight.taskId], not by [GlyphPrewarmKey] alone: after
 * [invalidate], a new flight may reuse the same weight/locale; an older coroutine must not clear
 * the new in-flight mark or latch success for a later failed pass.
 */
internal data class GlyphPrewarmKey(
    val fontWeightScale: Float,
    val localeTag: String,
)

/** One scheduled prewarm attempt; [taskId] is unique across [OhosFontGlyphPrewarm.invalidate]. */
internal data class GlyphPrewarmFlight(
    val taskId: Long,
    val key: GlyphPrewarmKey,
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

/**
 * Apply a finished prewarm only when [completing] is still the active flight (same [taskId]).
 * Stale completions after [invalidate] + reschedule with the same key are no-ops.
 */
internal fun applyGlyphPrewarmCompletion(
    completed: GlyphPrewarmKey?,
    inFlight: GlyphPrewarmFlight?,
    completing: GlyphPrewarmFlight,
    success: Boolean,
): Pair<GlyphPrewarmKey?, GlyphPrewarmFlight?> {
    if (inFlight?.taskId != completing.taskId) {
        return completed to inFlight
    }
    val nextCompleted = if (success) completing.key else completed
    return nextCompleted to null
}

internal object OhosFontGlyphPrewarm {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = platformLockObject()

    @Volatile private var completedKey: GlyphPrewarmKey? = null
    @Volatile private var inFlight: GlyphPrewarmFlight? = null
    @Volatile private var armedResolver: Resolver? = null
    @Volatile private var listenerInstalled = false
    private var nextTaskId: Long = 0L

    /**
     * Compact ASCII + common CJK sample. Keep short: cost is O(styles × chars) per family.
     */
    private const val SAMPLE =
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz" +
            "的一是不了人我在有他这为之大来以个中上们到说国和地也子时道出而要于就下得可你年生"

    /**
     * Remember [resolver] for the next FontCache materialization. Does **not** allocate FontCollection.
     * Call synchronously while composing (before first text layout).
     *
     * If this resolver already materialized a FontCache (e.g. after [invalidate] cleared the
     * completed key on a live controller), attempt [schedule] immediately — still gated by key.
     */
    fun arm(resolver: Resolver) {
        armedResolver = resolver
        ensureFontCacheCreatedListener()
        if (TextPlatformFontCache.isFontCacheMaterialized(resolver)) {
            schedule(resolver)
        }
    }

    /**
     * Drop [armedResolver] when this controller's resolver is about to
     * [TextPlatformFontCache.hardTrimAndCloseFontCacheOf]. Only clears if [resolver] is still the
     * armed one so a peer's dispose cannot disarm a live sibling.
     *
     * In-flight [schedule] still holds its own [Resolver] ref and is covered by `runCatching`
     * (closed FontCache → failed prewarm, no UAF). Disarm stops the create-listener from
     * re-scheduling against a closed cache.
     */
    fun disarm(resolver: Resolver) {
        if (armedResolver === resolver) {
            armedResolver = null
        }
    }

    private fun ensureFontCacheCreatedListener() {
        if (listenerInstalled) return
        synchronized(lock) {
            if (listenerInstalled) return
            TextPlatformFontCache.setOnPrivateFontCacheCreatedListener {
                val resolver = armedResolver ?: return@setOnPrivateFontCacheCreatedListener
                schedule(resolver)
            }
            listenerInstalled = true
        }
    }

    fun schedule(resolver: Resolver) {
        val key =
            GlyphPrewarmKey(
                fontWeightScale = OHOSResolveInterceptor.fontWeightScale,
                localeTag = OhosAppLocaleHolder.localeState.value.toLanguageTag(),
            )
        val flight =
            synchronized(lock) {
                if (!shouldScheduleGlyphPrewarm(completedKey, inFlight?.key, key)) {
                    return
                }
                GlyphPrewarmFlight(taskId = ++nextTaskId, key = key).also { inFlight = it }
            }
        scope.launch {
            val ok =
                runCatching {
                        resolver.preloadGlyphs(FontFamily.Default, SAMPLE)
                        resolver.preloadGlyphs(FontFamily.SansSerif, SAMPLE)
                    }
                    .isSuccess
            synchronized(lock) {
                val (nextCompleted, nextInFlight) =
                    applyGlyphPrewarmCompletion(
                        completed = completedKey,
                        inFlight = inFlight,
                        completing = flight,
                        success = ok,
                    )
                completedKey = nextCompleted
                inFlight = nextInFlight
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
            inFlight = null
            // Bump so any in-flight coroutine's taskId can never match a post-invalidate flight.
            nextTaskId++
        }
        if (reason.isNotEmpty()) {
            androidx.compose.ui.graphics.kLog.d(
                "OhosComposeMemory:",
                "OhosFontGlyphPrewarm.invalidate reason=$reason",
            )
        }
    }
}

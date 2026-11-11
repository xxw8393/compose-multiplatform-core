/*
 * Use of this source code is governed by the Apache 2.0 license.
 */

package androidx.compose.ui.platform

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.graphics.kLog

/**
 * CMP-owned memory reclaim severity. Independent of OS `onMemoryLevel` / TRIM codes;
 * [ComposeMemoryReclaim] maps host pressure into these tiers.
 */
enum class MemoryReclaimSeverity {
    /** Light shrink (≈ Moderate / UI_HIDDEN). */
    Soft,
    /** Deeper cache clear (≈ Low / BACKGROUND). */
    Normal,
    /** Aggressive reclaim including the hard font / Critical path. */
    Hard,
}

/**
 * Who requested reclaim. [System] is gated by
 * [OhosImageMemoryPolicy.systemLowMemoryReclaimEnabled]; [Manual] / [Framework] / [Lifecycle]
 * only require [OhosImageMemoryPolicy.autoMemoryReclaimEnabled].
 */
enum class MemoryReclaimSource {
    /** Host `onMemoryLevel` / TRIM / Messenger `compose.ui:LowMemory.notify`. */
    System,
    /** Ability hide / page lifecycle. */
    Lifecycle,
    /** Framework self-heal (GPU budget, scroll settle, etc.). */
    Framework,
    /** Demo button / tests / product-triggered trim. */
    Manual,
}

/**
 * Single entry for Compose OHOS memory reclaim.
 *
 * ```
 * onMemoryLevel ──► ComposeMemoryReclaim.request(…, source=System)
 * Hide / route   ──► ComposeMemoryReclaim.request(…, source=Lifecycle|Framework)
 * Demo button    ──► ComposeMemoryReclaim.request(Hard, source=Manual)
 * ```
 *
 * Dispatches through [LowMemoryMonitor] callbacks so existing reclaim strategies stay registered
 * once.
 */
@OptIn(InternalComposeApi::class)
object ComposeMemoryReclaim {
    /**
     * Nested-source stack. Reclaim dispatch is main-thread / synchronous on OHOS; avoid
     * `java.lang.ThreadLocal` (unavailable on K/N).
     */
    private val sourceStack = ArrayDeque<MemoryReclaimSource>()

    /** Source of the reclaim currently being dispatched; null outside [request]. */
    internal fun currentSource(): MemoryReclaimSource? = sourceStack.lastOrNull()

    /**
     * Request a framework reclaim. Prefer this over calling [LowMemoryMonitor] directly.
     *
     * @param severity Soft / Normal / Hard
     * @param source who initiated; `System` additionally requires
     *   [OhosImageMemoryPolicy.systemLowMemoryReclaimEnabled]
     * @param appInForeground best-effort; affects some image/L2 policies
     */
    fun request(
        severity: MemoryReclaimSeverity,
        source: MemoryReclaimSource = MemoryReclaimSource.Manual,
        appInForeground: Boolean = true,
    ) {
        if (!OhosImageMemoryPolicy.autoMemoryReclaimEnabled) {
            kLog.i(
                "ComposeMemoryReclaim:",
                "skip severity=${severity.name} source=${source.name} (autoMemoryReclaim disabled)",
            )
            return
        }
        if (source == MemoryReclaimSource.System &&
            !OhosImageMemoryPolicy.systemLowMemoryReclaimEnabled
        ) {
            kLog.i(
                "ComposeMemoryReclaim:",
                "skip severity=${severity.name} source=System (systemLowMemoryReclaim disabled)",
            )
            return
        }
        val level = severity.toLowMemoryLevel()
        kLog.i(
            "ComposeMemoryReclaim:",
            "request severity=${severity.name} source=${source.name} " +
                "foreground=$appInForeground → level=${level.name}",
        )
        sourceStack.addLast(source)
        try {
            LowMemoryMonitor.dispatchReclaim(level, appInForeground, source)
        } finally {
            sourceStack.removeLast()
        }
    }

    /** Convenience for demo / tests. */
    fun requestSoft(appInForeground: Boolean = true) =
        request(MemoryReclaimSeverity.Soft, MemoryReclaimSource.Manual, appInForeground)

    fun requestNormal(appInForeground: Boolean = true) =
        request(MemoryReclaimSeverity.Normal, MemoryReclaimSource.Manual, appInForeground)

    fun requestHard(appInForeground: Boolean = true) =
        request(MemoryReclaimSeverity.Hard, MemoryReclaimSource.Manual, appInForeground)

    /**
     * Maps the host raw memory level (OHOS 0/1/2 or Android `TRIM_*`) into [request] with
     * [MemoryReclaimSource.System].
     */
    fun requestFromHostRawLevel(rawLevel: Int, appInForeground: Boolean = true) {
        val androidSpace = isLikelyAndroidTrimMemoryRaw(rawLevel)
        val level =
            if (androidSpace) {
                mapAndroidTrimMemoryRawToLowMemoryLevel(rawLevel, appInForeground)
            } else {
                mapOhosMemoryLevelToLowMemoryLevel(rawLevel)
            }
        kLog.i(
            "ComposeMemoryReclaim:",
            "host raw=$rawLevel foreground=$appInForeground → ${level.name} " +
                "(${if (androidSpace) "android_trim" else "ohos_memory_level"})",
        )
        request(level.toSeverity(), MemoryReclaimSource.System, appInForeground)
    }
}

internal fun MemoryReclaimSeverity.toLowMemoryLevel(): LowMemoryLevel =
    when (this) {
        MemoryReclaimSeverity.Soft -> LowMemoryLevel.Moderate
        MemoryReclaimSeverity.Normal -> LowMemoryLevel.Low
        MemoryReclaimSeverity.Hard -> LowMemoryLevel.Critical
    }

internal fun LowMemoryLevel.toSeverity(): MemoryReclaimSeverity =
    when (this) {
        LowMemoryLevel.Moderate -> MemoryReclaimSeverity.Soft
        LowMemoryLevel.Low -> MemoryReclaimSeverity.Normal
        LowMemoryLevel.Critical -> MemoryReclaimSeverity.Hard
    }

/**
 * Whether low-memory style callbacks should run for the active [ComposeMemoryReclaim] dispatch.
 * Non-system sources only need [OhosImageMemoryPolicy.autoMemoryReclaimEnabled].
 */
internal fun OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch(): Boolean {
    if (!autoMemoryReclaimEnabled) return false
    return when (ComposeMemoryReclaim.currentSource()) {
        null, MemoryReclaimSource.System -> systemLowMemoryReclaimActive()
        MemoryReclaimSource.Manual,
        MemoryReclaimSource.Framework,
        MemoryReclaimSource.Lifecycle -> true
    }
}

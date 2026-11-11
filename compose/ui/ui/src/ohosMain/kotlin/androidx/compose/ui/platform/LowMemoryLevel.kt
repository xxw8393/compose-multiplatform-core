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
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.graphics.kLog

// Android ComponentCallbacks2.onTrimMemory — host should forward these int constants when possible.
private const val TRIM_MEMORY_RUNNING_MODERATE = 5
// RUNNING_MODERATE = 5: values in [5,10) map to [LowMemoryLevel.Moderate].
private const val TRIM_MEMORY_RUNNING_LOW = 10
private const val TRIM_MEMORY_RUNNING_CRITICAL = 15
private const val TRIM_MEMORY_UI_HIDDEN = 20
private const val TRIM_MEMORY_BACKGROUND = 40
private const val TRIM_MEMORY_MODERATE = 60
private const val TRIM_MEMORY_COMPLETE = 80

/**
 * HarmonyOS `@ohos.app.ability.AbilityConstant.MemoryLevel` as delivered by
 * `ApplicationContext.on('environment', { onMemoryLevel(level) })` (numeric enum).
 * Typical values: 0 = moderate pressure, 1 = low, 2 = critical — confirm against your SDK `AbilityConstant.MemoryLevel`.
 */
private const val OHOS_MEMORY_LEVEL_MODERATE = 0
private const val OHOS_MEMORY_LEVEL_LOW = 1
private const val OHOS_MEMORY_LEVEL_CRITICAL = 2

/**
 * Three-tier low memory level for Compose OHOS. [value] uses background-tier constants (20 / 40 / 60) for parity;
 * host raw codes are mapped in [LowMemoryMonitor.notifyLowMemoryFromHost] (HarmonyOS MemoryLevel or Android TRIM_MEMORY_*).
 */
enum class LowMemoryLevel(val value: Int) {
    /** ~ `TRIM_MEMORY_UI_HIDDEN` (20). */
    Moderate(TRIM_MEMORY_UI_HIDDEN),
    /** ~ `TRIM_MEMORY_BACKGROUND` (40). */
    Low(TRIM_MEMORY_BACKGROUND),
    /** ~ `TRIM_MEMORY_MODERATE` / `TRIM_MEMORY_COMPLETE` (60+). */
    Critical(TRIM_MEMORY_MODERATE),
}

/**
 * Low-memory callback. Implement this interface and register via [LowMemoryMonitor.addCallback];
 * when [LowMemoryMonitor.notifyLowMemory] is invoked, each callback runs its own reclaim strategy
 * (e.g. shrink offscreen cache, image cache). Payload from ArkTS is `rawLevel,foreground` (`1`/`0`).
 */
fun interface OnLowMemoryCallback {
    /**
     * @param appInForeground best-effort from ArkTS `WindowStage` (RESUMED/SHOWN/ACTIVE vs PAUSED/HIDDEN/INACTIVE);
     *   used to split reclaim policy; native-only callers may pass `true` if unknown.
     */
    fun onLowMemory(level: LowMemoryLevel, appInForeground: Boolean)
}

/**
 * Central low-memory monitor and multi-callback dispatch. The host (ArkTS/UIAbility or NAPI) **must**
 * call [notifyLowMemory] when it receives system low-memory or lifecycle events; all listeners
 * registered via [addCallback] are invoked in turn.
 *
 * **Host integration required:** registered callbacks (e.g. [OhosLowMemoryDefaults] for
 * [OhosOffscreenSnapshotBudget], [OhosImageCache] empty-cache) run on notify. If the host does **not** wire
 * HarmonyOS `EnvironmentCallback.onMemoryLevel` (or equivalent) to [notifyLowMemory], low-memory
 * handling is effectively disabled and caches will not be reclaimed under memory pressure.
 *
 * Host side (preferred): `applicationContext.on('environment', { onMemoryLevel })` → Messenger
 * `compose.ui:LowMemory.notify` with `rawLevel` = HarmonyOS **AbilityConstant.MemoryLevel** (typically 0/1/2).
 * NAPI or other hosts may still send Android **ComponentCallbacks2** `TRIM_MEMORY_*` values (≥ 5).
 *
 * **Raw level mapping:**
 * - If `rawLevel >= TRIM_MEMORY_RUNNING_MODERATE` (5): treat as Android [onTrimMemory] int — use [appInForeground]
 *   for RUNNING_* vs UI_HIDDEN / BACKGROUND / MODERATE / COMPLETE buckets.
 * - Otherwise: treat as HarmonyOS **MemoryLevel** (see [mapOhosMemoryLevelToLowMemoryLevel]); [appInForeground]
 *   is still passed to callbacks for reclaim policy, but does not change the three-tier bucket for 0/1/2.
 */
@OptIn(InternalComposeApi::class)
object LowMemoryMonitor {
    private val lock = platformLockObject()
    private val callbacks = mutableListOf<OnLowMemoryCallback>()

    init {
        OhosLowMemoryDefaults.register()
    }

    /**
     * Register a low-memory callback. All registered callbacks are invoked when [notifyLowMemory] is called.
     * Modules register here and implement their own reclaim strategy.
     */
    fun addCallback(callback: OnLowMemoryCallback) {
        synchronized(lock) {
            if (callback in callbacks) {
                kLog.d("LowMemory: addCallback ignored (duplicate) callback=${callback.identity()}")
                return
            }
            callbacks.add(callback)
            kLog.i("LowMemory: addCallback callback=${callback.identity()} total=${callbacks.size}")
        }
    }

    /**
     * Unregister a callback. Pass the same instance that was used with [addCallback] to remove it.
     */
    fun removeCallback(callback: OnLowMemoryCallback) {
        synchronized(lock) {
            val removed = callbacks.remove(callback)
            kLog.i(
                "LowMemory: removeCallback callback=${callback.identity()} removed=$removed total=${callbacks.size}"
            )
        }
    }

    /**
     * Notify reclaim at [level]. Prefer [ComposeMemoryReclaim.request] for new call sites.
     * Routes through [ComposeMemoryReclaim] with [MemoryReclaimSource.System] so the
     * [OhosImageMemoryPolicy.systemLowMemoryReclaimEnabled] gate stays consistent everywhere.
     */
    fun notifyLowMemory(level: LowMemoryLevel, appInForeground: Boolean = true) {
        ComposeMemoryReclaim.request(
            severity = level.toSeverity(),
            source = MemoryReclaimSource.System,
            appInForeground = appInForeground,
        )
    }

    /**
     * Maps [rawLevel] from the host: either HarmonyOS **MemoryLevel** (0/1/2, …) from ArkTS
     * `onMemoryLevel`, or Android-style **TRIM_MEMORY_*** (≥ 5) from NAPI / tests.
     * Adapter only — the real dispatch is [ComposeMemoryReclaim.requestFromHostRawLevel].
     */
    fun notifyLowMemoryFromHost(rawLevel: Int, appInForeground: Boolean = true) {
        ComposeMemoryReclaim.requestFromHostRawLevel(rawLevel, appInForeground)
    }

    /**
     * Internal sink used by [ComposeMemoryReclaim]. Invokes the registered [OnLowMemoryCallback]s
     * in turn.
     */
    internal fun dispatchReclaim(
        level: LowMemoryLevel,
        appInForeground: Boolean,
        source: MemoryReclaimSource,
    ) {
        val list = synchronized(lock) { callbacks.toList() }
        kLog.i(
            "LowMemory: Dispatch begin level=${level.name}(${level.value}) foreground=$appInForeground " +
                "source=${source.name} callbacks=${list.size}"
        )
        list.forEach { callback ->
            try {
                callback.onLowMemory(level, appInForeground)
                kLog.d(
                    "LowMemory: Callback success callback=${callback.identity()} level=${level.name} " +
                        "source=${source.name} foreground=$appInForeground"
                )
            } catch (t: Throwable) {
                kLog.e(
                    "LowMemory: Callback failed callback=${callback.identity()} level=${level.name} " +
                        "source=${source.name} foreground=$appInForeground error=${t.message}"
                )
            }
        }
        kLog.i(
            "LowMemory: Dispatch end level=${level.name} source=${source.name} foreground=$appInForeground"
        )
    }
}

/** True when [rawLevel] is in the Android `ComponentCallbacks2.onTrimMemory` value space (≥ RUNNING_MODERATE). */
internal fun isLikelyAndroidTrimMemoryRaw(rawLevel: Int): Boolean = rawLevel >= TRIM_MEMORY_RUNNING_MODERATE

/**
 * Maps HarmonyOS [AbilityConstant.MemoryLevel] (small non-negative integers) to [LowMemoryLevel].
 * Unknown values map to [LowMemoryLevel.Moderate] (conservative).
 */
internal fun mapOhosMemoryLevelToLowMemoryLevel(level: Int): LowMemoryLevel =
    when (level) {
        OHOS_MEMORY_LEVEL_CRITICAL,
        3 -> LowMemoryLevel.Critical // 3: forward-compatible if API adds another critical tier
        OHOS_MEMORY_LEVEL_LOW -> LowMemoryLevel.Low
        OHOS_MEMORY_LEVEL_MODERATE -> LowMemoryLevel.Moderate
        else -> LowMemoryLevel.Moderate
    }

/** @see LowMemoryMonitor — split thresholds match `ComponentCallbacks2` TRIM_MEMORY_* documentation. */
internal fun mapAndroidTrimMemoryRawToLowMemoryLevel(rawLevel: Int, appInForeground: Boolean): LowMemoryLevel {
    if (appInForeground && rawLevel < TRIM_MEMORY_UI_HIDDEN) {
        return when {
            rawLevel >= TRIM_MEMORY_RUNNING_CRITICAL -> LowMemoryLevel.Critical
            rawLevel >= TRIM_MEMORY_RUNNING_LOW -> LowMemoryLevel.Low
            else -> LowMemoryLevel.Moderate
        }
    }
    return when {
        rawLevel >= TRIM_MEMORY_COMPLETE -> LowMemoryLevel.Critical
        rawLevel >= TRIM_MEMORY_MODERATE -> LowMemoryLevel.Critical
        rawLevel >= TRIM_MEMORY_BACKGROUND -> LowMemoryLevel.Low
        rawLevel >= TRIM_MEMORY_UI_HIDDEN -> LowMemoryLevel.Moderate
        else -> LowMemoryLevel.Moderate
    }
}

private fun OnLowMemoryCallback.identity(): String = toString()

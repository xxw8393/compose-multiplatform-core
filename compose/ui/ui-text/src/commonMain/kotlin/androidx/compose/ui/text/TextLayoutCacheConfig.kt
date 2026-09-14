/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.ui.text

import kotlin.concurrent.Volatile

/**
 * Runtime caps for Skiko/Harmony text layout caches:
 * [androidx.compose.ui.text.platform.SkiaParagraphIntrinsicsCache] and
 * [androidx.compose.foundation.text.modifiers.GlobalMultiParagraphCache].
 *
 * Defaults 128 / 256 target real feed/list workloads (mostly unique strings per row).
 * Set either cap to 0 to disable new cache inserts on that tier (demo / A/B).
 */
object TextLayoutCacheConfig {
    const val DEFAULT_INTRINSICS_MAX_ENTRIES: Int = 128
    const val DEFAULT_MULTIPARAGRAPH_MAX_ENTRIES: Int = 256

    @Volatile
    var intrinsicsMaxEntries: Int = DEFAULT_INTRINSICS_MAX_ENTRIES
        set(value) {
            field = value.coerceAtLeast(0)
        }

    @Volatile
    var multiParagraphMaxEntries: Int = DEFAULT_MULTIPARAGRAPH_MAX_ENTRIES
        set(value) {
            field = value.coerceAtLeast(0)
        }

    // region ohos
    @Volatile private var isOhosPlatform: Boolean = false

    /** Runtime gate for the OHOS-only Foundation MultiParagraph cache. */
    @Volatile var multiParagraphCacheEnabled: Boolean = true

    /** True only when both the current Skiko target and the runtime switch enable this cache. */
    val useGlobalMultiParagraphCache: Boolean
        get() = isOhosPlatform && multiParagraphCacheEnabled

    internal fun updateIsOhosPlatform(value: Boolean) {
        isOhosPlatform = value
    }
    // endregion
}

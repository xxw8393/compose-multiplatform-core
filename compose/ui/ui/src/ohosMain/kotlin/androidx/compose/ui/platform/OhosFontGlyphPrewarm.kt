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

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontFamily.Resolver
import androidx.compose.ui.text.font.preloadGlyphs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Background glyph prewarm after a [FontFamily.Resolver] is (re)created.
 *
 * Does **not** avoid `SkFontMgr_New_OHOS` / `buildRangeIndex` (that stays on the create path). It
 * only moves the first FreeType `onCharsToGlyphs` work off the layout/main thread so a second
 * Compose instance is less likely to hit `SkSemaphore` → `THREAD_BLOCK_6S`.
 */
internal object OhosFontGlyphPrewarm {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Compact ASCII + common CJK sample. Keep short: cost is O(styles × chars) per family.
     */
    private const val SAMPLE =
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz" +
            "的一是不了人我在有他这为之大来以个中上们到说国和地也子时道出而要于就下得可你年生"

    fun schedule(resolver: Resolver) {
        scope.launch {
            runCatching {
                resolver.preloadGlyphs(FontFamily.Default, SAMPLE)
                resolver.preloadGlyphs(FontFamily.SansSerif, SAMPLE)
            }
        }
    }
}

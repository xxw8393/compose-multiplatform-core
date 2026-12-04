/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

package androidx.compose.foundation.text.modifiers

import androidx.compose.foundation.platform.makeSynchronizedObject
import androidx.compose.foundation.platform.synchronized
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.MultiParagraph
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection

internal data class RichTextLayoutKey(
    val text: AnnotatedString,
    val style: TextStyle,
    val density: Float,
    val fontScale: Float,
    val constraints: Constraints,
    val maxLines: Int,
    val overflow: TextOverflow,
    val softWrap: Boolean,
    val direction: LayoutDirection,
    val resolver: FontFamily.Resolver,
)

internal expect fun richTextLayoutReuseCache(): RichTextLayoutReuseCache?

internal class RichTextLayoutReuseCache(private val maxEntries: Int = 256) {
    // Lookup and layout happen on the owning UI thread. The memory callback can clear from another.
    private val lock = makeSynchronizedObject()
    private val layouts = LinkedHashMap<RichTextLayoutKey, MultiParagraph>()

    fun get(key: RichTextLayoutKey): MultiParagraph? = synchronized(lock) {
        val layout = layouts.remove(key)
        if (layout == null || layout.intrinsics.hasStaleResolvedFonts) return@synchronized null
        layouts[key] = layout
        layout
    }

    fun put(key: RichTextLayoutKey, layout: MultiParagraph) = synchronized(lock) {
        if (!layout.intrinsics.hasStaleResolvedFonts) {
            layouts.remove(key)
            layouts[key] = layout
            if (layouts.size > maxEntries) layouts.remove(layouts.keys.first())
        }
    }

    fun clear() = synchronized(lock) { layouts.clear() }
}

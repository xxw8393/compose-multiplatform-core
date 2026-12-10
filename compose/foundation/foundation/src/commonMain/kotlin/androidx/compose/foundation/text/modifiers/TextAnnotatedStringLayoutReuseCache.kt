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
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal data class TextAnnotatedStringLayoutKey(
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

internal expect fun textAnnotatedStringLayoutReuseCache(): TextAnnotatedStringLayoutReuseCache?

internal val TextAnnotatedStringLayoutIdleTimeout = 30.seconds

internal class TextAnnotatedStringLayoutReuseCache(
    private val maxEntries: Int = 256,
    private val onStore: () -> Unit,
) {
    // Lookup and layout happen on the owning UI thread. The memory callback can clear from another.
    private val lock = makeSynchronizedObject()
    private val layouts = LinkedHashMap<TextAnnotatedStringLayoutKey, MultiParagraph>()
    private var lastUse = TimeSource.Monotonic.markNow()

    /** Acquire a hold that protects the caller while a memory callback can clear the cache. */
    fun acquire(key: TextAnnotatedStringLayoutKey): MultiParagraph? = synchronized(lock) {
        val layout = layouts.remove(key) ?: return@synchronized null
        if (layout.intrinsics.hasStaleResolvedFonts) {
            layout.releaseRetainedNativeResources()
            return@synchronized null
        }
        layouts[key] = layout
        lastUse = TimeSource.Monotonic.markNow()
        layout.retainNativeResources()
        layout
    }

    fun put(key: TextAnnotatedStringLayoutKey, layout: MultiParagraph) {
        synchronized(lock) {
            if (layout.intrinsics.hasStaleResolvedFonts) return
            val previous = layouts.remove(key)
            layouts[key] = layout
            if (previous !== layout) {
                layout.retainNativeResources()
                previous?.releaseRetainedNativeResources()
            }
            lastUse = TimeSource.Monotonic.markNow()
            if (layouts.size > maxEntries) {
                layouts.remove(layouts.keys.first())?.releaseRetainedNativeResources()
            }
        }
        onStore()
    }

    /** Returns whether this cache still has reusable entries after the sweep. */
    fun retainWhileActive(): Boolean = synchronized(lock) {
        if (lastUse.elapsedNow() >= TextAnnotatedStringLayoutIdleTimeout) clearLocked()
        layouts.isNotEmpty()
    }

    fun clear() = synchronized(lock) { clearLocked() }

    private fun clearLocked() {
        for (layout in layouts.values) {
            layout.releaseRetainedNativeResources()
        }
        layouts.clear()
    }
}

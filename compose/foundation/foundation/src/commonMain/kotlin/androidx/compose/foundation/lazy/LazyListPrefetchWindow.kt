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

@file:Suppress("DEPRECATION") // b/420551535

package androidx.compose.foundation.lazy

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.layout.LazyLayoutPrefetchState.PrefetchHandle
import androidx.compose.foundation.lazy.layout.PromotablePrefetchHandle
import androidx.compose.ui.unit.Constraints

@OptIn(ExperimentalFoundationApi::class)
internal interface LazyListWindowScope : LazyListPrefetchScope {
    val prefetchConstraints: Constraints
    fun itemKey(index: Int): Any?
    fun scheduleLookahead(index: Int): PrefetchHandle
}

@OptIn(ExperimentalFoundationApi::class)
internal class LazyListPrefetchWindow {
    private class Slot(val key: Any, val handle: PrefetchHandle)

    private val slots = mutableMapOf<Int, Slot>()
    private var constraints: Constraints? = null
    private var previousNearest = -1
    private var previousDirection = 0
    private var previousCount = 0

    fun update(
        scope: LazyListWindowScope,
        info: LazyListLayoutInfo,
        delta: Float,
        refreshKeys: Boolean,
    ): PrefetchHandle? {
        val visible = info.visibleItemsInfo
        if (visible.isEmpty() || !ComposeFoundationFlags.isLazyLayoutPrefetchEnabled) {
            clear()
            return null
        }
        val step = if (delta < 0) 1 else -1
        val edge = if (step > 0) visible.last().index else visible.first().index
        val nearest = edge + step
        val count = info.totalItemsCount
        val currentConstraints = scope.prefetchConstraints
        if (currentConstraints != constraints || step != previousDirection) clear()
        if (
            !refreshKeys && nearest == previousNearest && count == previousCount &&
                slots.containsKey(nearest)
        ) {
            return slots[nearest]?.handle
        }
        previousNearest = nearest
        previousDirection = step
        previousCount = count
        constraints = currentConstraints

        val iterator = slots.iterator()
        while (iterator.hasNext()) {
            val (index, slot) = iterator.next()
            val distance = (index - edge) * step
            if (
                distance !in 1..WindowSize ||
                    index !in 0 until count ||
                    (refreshKeys && scope.itemKey(index) != slot.key)
            ) {
                slot.handle.cancel()
                iterator.remove()
            }
        }
        var index = nearest
        repeat(WindowSize) {
            if (index !in 0 until count) return slots[nearest]?.handle
            val existing = slots[index]
            if (existing == null) {
                val key = scope.itemKey(index)
                if (key != null) {
                    val handle =
                        if (index == nearest) scope.schedulePrefetch(index)
                        else scope.scheduleLookahead(index)
                    slots[index] = Slot(key, handle)
                }
            } else if (index == nearest) {
                (existing.handle as? PromotablePrefetchHandle)?.promote()
            }
            index += step
        }
        return slots[nearest]?.handle
    }

    fun clear() {
        slots.values.forEach { it.handle.cancel() }
        slots.clear()
        previousNearest = -1
        previousDirection = 0
        previousCount = 0
        constraints = null
    }

    private companion object {
        const val WindowSize = 4
    }
}

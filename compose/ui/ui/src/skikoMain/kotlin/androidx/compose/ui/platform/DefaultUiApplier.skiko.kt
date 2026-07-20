/*
 * Copyright 2020 The Android Open Source Project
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

import androidx.compose.runtime.AbstractApplier
import androidx.compose.ui.node.LayoutNode
import androidx.compose.ui.util.trace
import androidx.compose.ui.util.traceValue

internal class DefaultUiApplier(
    root: LayoutNode
) : AbstractApplier<LayoutNode>(root) {
    private var insertCount = 0
    private var removeCount = 0
    private var moveCount = 0

    override fun onBeginChanges() {
        insertCount = 0
        removeCount = 0
        moveCount = 0
    }

    override fun insertTopDown(index: Int, instance: LayoutNode) {
        // ignored. Building tree bottom-up
    }

    override fun insertBottomUp(index: Int, instance: LayoutNode) {
        insertCount++
        current.insertAt(index, instance)
    }

    override fun remove(index: Int, count: Int) {
        removeCount += count
        current.removeAt(index, count)
    }

    override fun move(from: Int, to: Int, count: Int) {
        moveCount += count
        current.move(from, to, count)
    }

    override fun onClear() {
        root.removeAll()
    }

    override fun onEndChanges() {
        trace("DefaultUiApplier:onEndChanges") {
            super.onEndChanges()
            traceValue("CMP:ui:applier:insert_count", insertCount.toLong())
            traceValue("CMP:ui:applier:remove_count", removeCount.toLong())
            traceValue("CMP:ui:applier:move_count", moveCount.toLong())
            root.owner?.onEndApplyChanges()
        }
    }
}

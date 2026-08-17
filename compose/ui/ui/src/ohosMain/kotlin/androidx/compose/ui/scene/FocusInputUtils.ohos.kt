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

package androidx.compose.ui.scene

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusOwner
import androidx.compose.ui.focus.FocusTargetNode
import androidx.compose.ui.platform.PlatformTextInputModifierNode

internal fun FocusOwner.isActiveFocusOnTextInput(): Boolean {
    val target = activeFocusTargetNode ?: return false
    if (!target.isAttached) return false
    return target.hasPlatformTextInputInFocusHierarchy()
}

private fun FocusTargetNode.hasPlatformTextInputInFocusHierarchy(): Boolean {
    if (node.containsPlatformTextInputInModifierChain()) return true
    val tailNode = node.coordinator?.tail?.node ?: return false
    return tailNode.containsPlatformTextInputInModifierChain()
}

private fun Modifier.Node.containsPlatformTextInputInModifierChain(): Boolean {
    var current: Modifier.Node? = this
    while (current != null) {
        if (current is PlatformTextInputModifierNode) return true
        current = current.parent
    }
    return false
}

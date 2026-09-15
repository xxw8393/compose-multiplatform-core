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

package androidx.compose.ui.arkui.window

/** UI-thread registry. Window information remains available when rotation participation is off. */
internal class WindowManagerRegistry<T : Any> {
    private class Entry<T>(
        val manager: T,
        var windowKey: String,
        var visible: Boolean,
        var participating: Boolean,
        var windowActivation: Long,
        var rotationActivation: Long,
    )

    private val entries = mutableListOf<Entry<T>>()
    private var nextActivation = 0L

    fun update(manager: T, windowKey: String, visible: Boolean, participating: Boolean) {
        val entry = entries.firstOrNull { it.manager === manager }
        if (entry == null) {
            val activation = ++nextActivation
            entries.add(Entry(manager, windowKey, visible, participating, activation, activation))
            return
        }
        val windowChanged = entry.windowKey != windowKey
        if (windowChanged || (!entry.visible && visible)) {
            entry.windowActivation = ++nextActivation
        }
        if (
            windowChanged || (!(entry.visible && entry.participating) && visible && participating)
        ) {
            entry.rotationActivation = ++nextActivation
        }
        entry.windowKey = windowKey
        entry.visible = visible
        entry.participating = participating
    }

    fun remove(manager: T) {
        entries.removeAll { it.manager === manager }
    }

    fun rotationManager(windowKey: String? = null): T? =
        entries
            .filter {
                it.visible && it.participating && (windowKey == null || it.windowKey == windowKey)
            }
            .maxByOrNull { it.rotationActivation }
            ?.manager

    /** Prefer a visible Host; a hidden but live window can still answer read-only queries. */
    fun windowManager(): T? =
        (entries.filter { it.visible }.maxByOrNull { it.windowActivation }
                ?: entries.maxByOrNull { it.windowActivation })
            ?.manager
}

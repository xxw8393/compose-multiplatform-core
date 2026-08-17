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

package androidx.compose.ui.platform.textinput

/**
 * Keeps process-wide OHOS IME callbacks safe when more than one Compose host exists.
 *
 * The most recently bound host is active. Removing it restores the previous host instead of
 * clearing an unrelated callback that is still alive.
 */
internal class OwnedCallbackRegistry<T : Any> {
    private data class Entry<T : Any>(val owner: Any, val value: T)

    private val entries = mutableListOf<Entry<T>>()

    val current: T?
        get() = entries.lastOrNull()?.value

    fun bind(owner: Any, value: T) {
        unbind(owner)
        entries += Entry(owner, value)
    }

    fun unbind(owner: Any) {
        entries.removeAll { it.owner === owner }
    }
}

/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.compose.ui.res

/** Each drawing root contributes at most one use of a shared image, regardless of draw count. */
internal class OhosImageDisplaySet {
    private val held = mutableSetOf<OhosPurgeableImageUsage>()

    val isEmpty get() = held.isEmpty()

    fun holds(usage: OhosPurgeableImageUsage) = usage in held

    fun protect(usage: OhosPurgeableImageUsage): Boolean = holds(usage) || (usage.acquireDisplay() && held.add(usage))

    fun releaseUnused(
        needed: Set<OhosPurgeableImageUsage>,
        allowReclaim: Boolean = true,
    ) {
        val iterator = held.iterator()
        while (iterator.hasNext()) {
            val usage = iterator.next()
            if (usage !in needed) {
                usage.releaseDisplay(allowReclaim)
                iterator.remove()
            }
        }
    }

    fun dispose(allowReclaim: Boolean = true) {
        releaseUnused(emptySet(), allowReclaim)
    }
}

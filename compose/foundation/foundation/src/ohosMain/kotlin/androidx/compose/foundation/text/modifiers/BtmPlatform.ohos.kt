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
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.platform.LowMemoryMonitor
import androidx.compose.ui.platform.OnLowMemoryCallback
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.concurrent.ThreadLocal
import kotlin.native.ref.WeakReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal actual val isOhosBtmPlatform: Boolean
    get() = true

@ThreadLocal
internal actual var currentBtmOwner: OwnerToken? = null

@ThreadLocal
internal actual var retainPlainTextForReentry: Boolean = false

@OptIn(InternalComposeApi::class)
private object PlainTextRetentionMemoryCallback {
    init {
        LowMemoryMonitor.addCallback(OnLowMemoryCallback { _, _ ->
            TextPreparationCoordinator.clearRetainedPlainLayouts()
        })
    }

    fun ensureRegistered() = Unit
}

internal actual fun ensurePlainTextRetentionMemoryCallback() =
    PlainTextRetentionMemoryCallback.ensureRegistered()

// Each UI thread reuses only the native layout objects it created.
@ThreadLocal private var layoutReuseCache: RichTextLayoutReuseCache? = null

internal actual fun richTextLayoutReuseCache(): RichTextLayoutReuseCache? =
    layoutReuseCache ?: RichTextLayoutReuseCache(onStore = RichTextLayoutCaches::scheduleSweep).also { cache ->
        layoutReuseCache = cache
        RichTextLayoutCaches.register(cache)
    }

// Register once per process without extending the lifetime of any thread's cache.
@OptIn(ExperimentalNativeApi::class, InternalComposeApi::class)
private object RichTextLayoutCaches {
    private val lock = makeSynchronizedObject()
    private val caches = mutableListOf<WeakReference<RichTextLayoutReuseCache>>()
    private val scope = CoroutineScope(SupervisorJob() + textPrefetchWorkerCoroutineContext())
    private var sweepScheduled = false

    init {
        LowMemoryMonitor.addCallback(OnLowMemoryCallback { _, _ ->
            val liveCaches = synchronized(lock) {
                caches.removeAll { it.get() == null }
                caches.mapNotNull { it.get() }
            }
            liveCaches.forEach { it.clear() }
        })
    }

    fun scheduleSweep() {
        synchronized(lock) {
            if (sweepScheduled) return
            sweepScheduled = true
        }
        scope.launch {
            do {
                delay(RichTextLayoutIdleTimeout)
                val hasActiveCaches = synchronized(lock) {
                    var hasEntries = false
                    val iter = caches.iterator()
                    while (iter.hasNext()) {
                        val cache = iter.next().get()
                        if (cache == null) {
                            iter.remove()
                        } else if (cache.retainWhileActive()) {
                            hasEntries = true
                        }
                    }
                    sweepScheduled = hasEntries
                    hasEntries
                }
            } while (hasActiveCaches)
        }
    }

    fun register(cache: RichTextLayoutReuseCache) {
        synchronized(lock) {
            caches.removeAll { it.get() == null }
            caches.add(WeakReference(cache))
        }
    }
}

/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized

/**
 * Choreographer singleton manager for the main thread, vsync callbacks are from XComponent.
 */
object ChoreographerManager {

    private var curFrameTimeNs = 0L
    private val backingCallbacks1 = ArrayList<FrameCallback>()
    private val backingCallbacks2 = ArrayList<FrameCallback>()
    private var callbacks = backingCallbacks1
    private val lock = platformLockObject()
    private var onNewCallback: (() -> Unit)? = null

    /** Observers notified on every VSync (for FPS / long-frame / dropped-frame stats); not involved in callback swap. */
    private val vsyncObservers = mutableListOf<(Long) -> Unit>()
    private val observersLock = platformLockObject()

    fun addVsyncObserver(observer: (Long) -> Unit) {
        synchronized(observersLock) { vsyncObservers.add(observer) }
    }

    fun removeVsyncObserver(observer: (Long) -> Unit) {
        synchronized(observersLock) { vsyncObservers.remove(observer) }
    }

    fun setOnNewCallbackListener(listener: (() -> Unit)?) {
        synchronized(lock) {
            onNewCallback = listener
        }
    }

    /**
     * Run on main or worker thread.
     */
    fun postFrameCallback(callback: FrameCallback) {
        synchronized(lock) {
            callbacks.add(callback)
            onNewCallback?.invoke()
        }
    }

    /**
     * Run on main thread.
     */
    fun removeFrameCallback(callback: FrameCallback) {
        synchronized(lock) {
            callbacks.remove(callback)
        }
    }

    /**
     * Check if there are pending callbacks.
     */
    fun hasPendingCallbacks(): Boolean {
        synchronized(lock) {
            return callbacks.isNotEmpty()
        }
    }

    /**
     * Run on main thread.
     */
    fun onVsync(timestamp: Long) {
        if (curFrameTimeNs == timestamp) {
            return
        }
        curFrameTimeNs = timestamp
        val observers = synchronized(observersLock) { vsyncObservers.toList() }
        observers.forEach { it(timestamp) }
        var list: ArrayList<FrameCallback>? = null
        synchronized(lock) {
            list = callbacks
            callbacks = if (callbacks === backingCallbacks1) {
                backingCallbacks2
            } else {
                backingCallbacks1
            }
        }
        list?.forEach { it.doFrame(timestamp) }
        list?.clear()
    }

    /**
     * Get current frame timestamp in ns.
     */
    fun getCurFrameTimeNs(): Long = curFrameTimeNs
}

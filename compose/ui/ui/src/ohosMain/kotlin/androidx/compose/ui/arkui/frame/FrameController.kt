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

package androidx.compose.ui.arkui.frame

import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.OhosComposeControllerIdContracts
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_registerFrameCallback
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_xcomponent_unregisterFrameCallback
import androidx.compose.ui.platform.DefaultException
import kotlinx.atomicfu.atomic
import kotlinx.cinterop.COpaquePointer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Frame Controller
 *
 * @author nathanwwang
 */
internal class FrameController(
    private val controllerId: String = "unknown",
    private val renderProvider: () -> COpaquePointer?
) {

    companion object {
        private const val TAG = "VsyncOnDemand"
        private const val UNREGISTER_FRAME_CALLBACK_DELAY_TIME_MS = 50L
    }

    /**
     * Matches [OhosComposeControllerIdContracts.AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID].
     * The first auto-generated id is the whole-page main surface. Its deferred unregister
     * policy differs from an embedded `Compose_n`.
     */
    private fun isMultiInstance(): Boolean {
        return controllerId.startsWith(OhosComposeControllerIdContracts.AUTO_GENERATED_CONTROLLER_ID_PREFIX) && controllerId != OhosComposeControllerIdContracts.AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID
    }

    /**
     * While two or more embedded surfaces are active on one page, avoid 50ms delayed unregister
     * ping-pong between peers (Compose_A / Compose_B or Compose_9 / Compose_10).
     */
    private fun shouldRetainVsyncForMultiSurface(): Boolean {
        if (!isMultiInstance()) return false
        return BasicArkUIViewController.getActiveControllerCount() > 1
    }

    private var delayJob: Job? = null
    private val delayScope = CoroutineScope(Dispatchers.Main)

    private val delayStarted = atomic(0)
    private val frameCallbackRegistered = atomic(false)
    private val disposed = atomic(false)
    /** When true (Skia page/surface inactive), [requireFrameCallback] is a no-op and registration is torn down. */
    private val nativeVsyncSuspended = atomic(0)

    /**
     * Marks frame callback as required and cancels any pending delayed unregister task.
     * @param reason Call site reason for logging (e.g. invalidate, requestSyncRefresh, page_show, surface_show).
     */
    fun requireFrameCallback(reason: String = "unknown") {
        if (disposed.value) {
            androidx.compose.ui.graphics.kLog.w("$TAG[id=$controllerId] Already disposed!!!")
            return
        }
        if (delayStarted.compareAndSet(1, 0)) {
            val multiInstance = isMultiInstance()
            androidx.compose.ui.graphics.kLog.i("$TAG[id=$controllerId] reason=cancel_delay_unregister multiInstance=$multiInstance")
            androidx.compose.ui.graphics.kLog.i("FrameController [$controllerId] cancel delay unregister frameCallback.")
            delayJob?.cancel(DefaultException.exception)
            delayJob = null
        }
        // LTPO / foreground: always refresh XComponent registration before nativeVsyncSuspended gate.
        if (reason == "page_show" || reason == "surface_show") {
            nativeVsyncSuspended.value = 0
            androidx.compose.ui.graphics.kLog.i("$TAG[id=$controllerId] reason=force_register source=$reason")
            frameCallbackRegistered.value = forceRegisterFrameCallback()
            return
        }
        if (nativeVsyncSuspended.value != 0) {
            androidx.compose.ui.graphics.kLog.i(
                "$TAG[id=$controllerId] reason=require_skipped source=$reason (native_vsync_suspended)"
            )
            return
        }
        if (frameCallbackRegistered.compareAndSet(false, true)) {
            androidx.compose.ui.graphics.kLog.i("$TAG[id=$controllerId] reason=require_register source=$reason")
            if (!registerFrameCallback()) {
                frameCallbackRegistered.value = false
            }
        }
    }

    /**
     * Schedules a delayed unregister (50ms) when frame callback is no longer needed.
     * Multi-surface pages keep Vsync registered until only one active peer remains (page hide).
     */
    fun releaseFrameCallback() {
        if (disposed.value) {
            androidx.compose.ui.graphics.kLog.w("$TAG[id=$controllerId] Already disposed!!!")
            return
        }
        if (shouldRetainVsyncForMultiSurface()) {
            //androidx.compose.ui.graphics.kLog.d("$TAG[id=$controllerId] reason=release_retained_for_multi_surface (activeInstanceCount=${BasicArkUIViewController.getActiveControllerCount()})")
            return
        }
        val multiInstance = isMultiInstance()
        if (!frameCallbackRegistered.value) {
            return
        }
        if (delayStarted.compareAndSet(0, 1)) {
            androidx.compose.ui.graphics.kLog.i("$TAG[id=$controllerId] reason=release_delayed multiInstance=$multiInstance")
            androidx.compose.ui.graphics.kLog.i("FrameController [$controllerId] schedule delay unregister frameCallback.")
            delayJob?.cancel(DefaultException.exception)
            delayJob = delayScope.postDelayed(UNREGISTER_FRAME_CALLBACK_DELAY_TIME_MS) {
                delayStarted.compareAndSet(1, 0)
                if (frameCallbackRegistered.compareAndSet(true, false)) {
                    unregisterFrameCallback()
                }
            }
        }
    }

    /**
     * Releases resources. This controller must not be used after dispose().
     */
    fun dispose() {
        if (disposed.compareAndSet(false, true)) {
            val multiInstance = isMultiInstance()
            androidx.compose.ui.graphics.kLog.i("$TAG[id=$controllerId] reason=dispose multiInstance=$multiInstance")
            delayJob?.cancel(DefaultException.exception)
            delayJob = null
            nativeVsyncSuspended.value = 0
            if (frameCallbackRegistered.compareAndSet(true, false)) {
                unregisterFrameCallback()
            }
        }
    }

    /**
     * Skia: when [suspended] is true, immediately unregister and block [requireFrameCallback] until cleared.
     */
    fun setNativeVsyncSuspended(suspended: Boolean) {
        if (disposed.value) return
        if (suspended) {
            nativeVsyncSuspended.value = 1
            delayJob?.cancel(DefaultException.exception)
            delayJob = null
            delayStarted.value = 0
            if (frameCallbackRegistered.compareAndSet(true, false)) {
                androidx.compose.ui.graphics.kLog.i("$TAG[id=$controllerId] reason=native_vsync_suspended_unregister")
                unregisterFrameCallback()
            }
        } else {
            nativeVsyncSuspended.value = 0
        }
    }

    private fun CoroutineScope.postDelayed(delayMillis: Long, action: () -> Unit): Job {
        return launch {
            delay(delayMillis)
            action()
        }
    }

    private fun forceRegisterFrameCallback(): Boolean {
        val render = renderProvider.invoke() ?: return false
        androidx_compose_ui_arkui_utils_xcomponent_unregisterFrameCallback(render)
        androidx_compose_ui_arkui_utils_xcomponent_registerFrameCallback(render)
        return true
    }

    private fun registerFrameCallback(): Boolean {
        val render = renderProvider.invoke() ?: return false
        androidx.compose.ui.graphics.kLog.d("$TAG[id=$controllerId] REGISTER_VSYNC (activeInstanceCount=${BasicArkUIViewController.getActiveControllerCount()})")
        androidx_compose_ui_arkui_utils_xcomponent_registerFrameCallback(render)
        return true
    }

    private fun unregisterFrameCallback() {
        val render = renderProvider.invoke() ?: return
        androidx.compose.ui.graphics.kLog.d("$TAG[id=$controllerId] UNREGISTER_VSYNC (activeInstanceCount=${BasicArkUIViewController.getActiveControllerCount()})")
        androidx_compose_ui_arkui_utils_xcomponent_unregisterFrameCallback(render)
    }
}


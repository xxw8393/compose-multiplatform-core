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

@file:OptIn(
    InternalComposeApi::class,
    androidx.compose.runtime.ExperimentalComposeApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class
)
package androidx.compose.ui.arkui.window

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.arkui.messenger.MessengerOwner
import androidx.compose.ui.arkui.messenger.send
import androidx.compose.ui.arkui.messenger.onReceive
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_clearPageDpiWindowId
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_setPageDpiWindowId
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.platform.FrameMetricsRefreshRateRegistry
import androidx.compose.ui.platform.InterfaceOrientation
import kotlin.concurrent.Volatile

/**
 * Window Stage Manager
 *
 * @author gavinbaoliu
 * @since 2025/4/7
 */
internal class WindowStageManager(
    messengerOwner: MessengerOwner
) : MessengerOwner by messengerOwner {
    private val onWindowStageEventBlocks: MutableList<(WindowStageEvent) -> Unit> = mutableListOf()
    private val onRotationChangedBlocks: MutableList<(InterfaceOrientation) -> Unit> = mutableListOf()
    private val onFoldDisplayModeChangedBlocks: MutableList<() -> Unit> = mutableListOf()
    private val onRefreshRateChangedBlocks: MutableList<(Float) -> Unit> = mutableListOf()

    private var lastOrientation: InterfaceOrientation? = null
    private val _preferredOrientation = mutableStateOf(WindowOrientation.UNSPECIFIED)
    val preferredOrientationState: State<WindowOrientation> get() = _preferredOrientation
    private var lastRefreshRateHz: Float? = null
    private var lastRefreshRateSource: String? = null
    private var pageVisible = true
    private var rotationParticipant = true
    private var registeredWindowId: Int? = null
    private var disposed = false

    init {
        messenger.onReceive(RECEIVE_ON_WINDOW_STAGE_EVENT, ::onReceiveWindowStageEvent)
        messenger.onReceive(RECEIVE_ON_ROTATION_CHANGED, ::onReceiveRotationChanged)
        messenger.onReceive(RECEIVE_ON_FOLD_DISPLAY_MODE_CHANGED, ::onReceiveFoldDisplayModeChanged)
        messenger.onReceive(RECEIVE_ON_REFRESH_RATE_CHANGED, ::onReceiveRefreshRateChanged)
        messenger.onReceive(RECEIVE_ON_REFRESH_RATE_SOURCE_CHANGED, ::onReceiveRefreshRateSourceChanged)
        messenger.onReceive(RECEIVE_ON_WINDOW_ID, ::onReceiveWindowId)
        messenger.onReceive(RECEIVE_ROTATION_REGISTRATION, ::onRotationRegistration)
    }

    /**
     * Stops dispatching and drops every registered block.
     *
     * The `disposed` guards above only stop delivery; the lists still pinned each lambda (and
     * through it, the caller's state) for as long as the manager was reachable. Clearing here is
     * what actually releases them.
     */
    internal fun dispose() {
        if (disposed) return
        disposed = true
        onWindowStageEventBlocks.clear()
        onRotationChangedBlocks.clear()
        onFoldDisplayModeChangedBlocks.clear()
        onRefreshRateChangedBlocks.clear()
        registeredWindowId = null
    }

    fun onWindowStageEvent(block: (WindowStageEvent) -> Unit): () -> Unit {
        onWindowStageEventBlocks.add(block)
        return { onWindowStageEventBlocks.remove(block) }
    }

    /**
     * Listen to rotation change (4-way orientation from rotationChange API, API 19+).
     * When not available, Kotlin side uses CAPI/container size fallback (2 directions).
     */
    fun onRotationChanged(block: (InterfaceOrientation) -> Unit): () -> Unit {
        onRotationChangedBlocks.add(block)
        lastOrientation?.let { block(it) }
        return { onRotationChangedBlocks.remove(block) }
    }

    fun onFoldDisplayModeChanged(block: () -> Unit): () -> Unit {
        onFoldDisplayModeChangedBlocks.add(block)
        return { onFoldDisplayModeChangedBlocks.remove(block) }
    }

    fun getPreferredOrientation(): WindowOrientation {
        val orientationValue = messenger.send(SEND_GET_PREFERRED_ORIENTATION)?.trim()?.toIntOrNull()
        val result = WindowOrientation.fromValue(orientationValue ?: _preferredOrientation.value.value)
            ?: _preferredOrientation.value
        _preferredOrientation.value = result
        return result
    }

    fun getDisplayOrientation(): Int {
        val result = messenger.send(SEND_GET_DISPLAY_ORIENTATION)?.trim()?.toIntOrNull()
        return result ?: 0
    }

    @Volatile
    private var cachedWindowId: Int? = null

    /**
     * Main window id from ArkTS `window.getWindowProperties().id`.
     * Used as the windowId parameter of the page-level DPI CAPI. Returns null when unavailable.
     */
    fun getWindowId(): Int? {
        if (disposed) return null
        cachedWindowId?.let { return it }
        val result = messenger.send(SEND_GET_WINDOW_ID)?.trim()?.toIntOrNull()
        if (result == null || result < 0) {
            kLog.d("WindowStageManager: getWindowId not ready yet")
            return null
        }
        cachedWindowId = result
        synchronizeWindowId()
        return result
    }

    private fun onReceiveWindowId(message: String) {
        if (disposed) return
        val id = message.trim().toIntOrNull()?.takeIf { it >= 0 } ?: return
        cachedWindowId = id
        synchronizeWindowId()
        kLog.d("WindowStageManager: onReceiveWindowId id=$id")
    }

    fun setPreferredOrientation(orientation: WindowOrientation) {
        if (disposed) return
        _preferredOrientation.value = orientation
        messenger.send(SEND_SET_PREFERRED_ORIENTATION, orientation.value.toString())
    }

    fun setPageVisible(visible: Boolean) {
        if (disposed || pageVisible == visible) return
        pageVisible = visible
        updateRegistration()
    }

    private fun onRotationRegistration(message: String) {
        if (disposed) return
        val parts = message.split(',')
        if (parts.size != 2) return
        val id = parts[0].toIntOrNull()?.takeIf { it >= 0 } ?: return
        when (parts[1]) {
            "-1" -> {
                clearActiveManager(this)
                return
            }
            "0",
            "1" -> rotationParticipant = parts[1] == "1"
            else -> return
        }
        cachedWindowId = id
        registeredWindowId = id
        updateRegistration()
    }

    private fun updateRegistration() {
        val id = registeredWindowId ?: return
        managers.update(this, id.toString(), pageVisible, rotationParticipant)
        synchronizeWindowId()
        managers.rotationManager()?.initializePreferredOrientation()
    }

    fun onRefreshRateChanged(block: (Float) -> Unit): () -> Unit {
        onRefreshRateChangedBlocks.add(block)
        lastRefreshRateHz?.let { block(it) }
        return { onRefreshRateChangedBlocks.remove(block) }
    }

    internal fun currentRefreshRateHz(): Float? = lastRefreshRateHz

    private fun onReceiveWindowStageEvent(message: String) {
        WindowStageEvent.valueOfOrNull(message)?.let { event ->
            onWindowStageEventBlocks.forEach { it(event) }
        } ?: run {
            kLog.w("WindowStageManager: onReceiveWindowStageEvent - WARNING: unknown event message=$message")
        }
    }

    private fun onReceiveRotationChanged(message: String) {
        val rotation = message.toUIntOrNull() ?: return
        val orientation = InterfaceOrientation.getByRawValue(rotation) ?: return
        lastOrientation = orientation
        kLog.d("WindowStageManager: onReceiveRotationChanged - rotation=$rotation, orientation=$orientation")
        onRotationChangedBlocks.forEach { it(orientation) }
    }

    private fun onReceiveFoldDisplayModeChanged(message: String): String {
        kLog.d("WindowStageManager: onReceiveFoldDisplayModeChanged - mode=$message")
        onFoldDisplayModeChangedBlocks.forEach { it() }
        return ""
    }

    private fun initializePreferredOrientation() {
        val pendingOrientation = WindowOrientationManager.consumePendingPreferredOrientation()
        if (pendingOrientation != null) {
            setPreferredOrientation(pendingOrientation)
        }
    }
    
    private fun onReceiveRefreshRateChanged(message: String) {
        val hz = message.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: return
        lastRefreshRateHz = hz
        FrameMetricsRefreshRateRegistry.update(hz, source = lastRefreshRateSource)
        kLog.d("WindowStageManager: onReceiveRefreshRateChanged - hz=$hz source=${lastRefreshRateSource ?: "unknown"}")
        onRefreshRateChangedBlocks.forEach { it(hz) }
    }

    private fun onReceiveRefreshRateSourceChanged(message: String) {
        val source = message.trim().ifBlank { return }
        lastRefreshRateSource = source
        FrameMetricsRefreshRateRegistry.update(lastRefreshRateHz, source)
        kLog.d("WindowStageManager: onReceiveRefreshRateSourceChanged - source=$source")
    }

    companion object {
        private const val SEND_GET_PREFERRED_ORIENTATION =
            "compose.ui:WindowStage.getPreferredOrientation"
        private const val SEND_SET_PREFERRED_ORIENTATION =
            "compose.ui:WindowStage.setPreferredOrientation"
        private const val SEND_GET_DISPLAY_ORIENTATION =
            "compose.ui:Display.getDisplayOrientation"
        private const val SEND_GET_WINDOW_ID =
            "compose.ui:WindowStage.getWindowId"
        private const val RECEIVE_ON_WINDOW_STAGE_EVENT =
            "compose.ui:WindowStage.onWindowStageEvent"
        private const val RECEIVE_ON_ROTATION_CHANGED =
            "compose.ui:WindowStage.onRotationChanged"
        private const val RECEIVE_ON_FOLD_DISPLAY_MODE_CHANGED =
            "compose.ui:WindowStage.onFoldDisplayModeChange"
        private const val RECEIVE_ON_WINDOW_ID =
            "compose.ui:WindowStage.onWindowId"
        private const val RECEIVE_ROTATION_REGISTRATION =
            "compose.ui:WindowStage.rotationRegistration"
        private val managers = WindowManagerRegistry<WindowStageManager>()

        @Volatile
        private var lastKnownWindowId: Int? = null

        internal fun clearActiveManager(expected: WindowStageManager) {
            expected.dispose()
            expected.cachedWindowId = null
            managers.remove(expected)
            synchronizeWindowId()
        }

        private fun synchronizeWindowId() {
            val id = managers.windowManager()?.cachedWindowId
            if (lastKnownWindowId == id) return
            lastKnownWindowId = id
            if (id == null) {
                androidx_compose_ui_arkui_utils_clearPageDpiWindowId()
            } else {
                androidx_compose_ui_arkui_utils_setPageDpiWindowId(id)
            }
        }

        internal fun activeManagerOrNull(): WindowStageManager? = managers.windowManager()

        internal fun rotationManagerOrNull(): WindowStageManager? = managers.rotationManager()

        /** Window-information cache follows live Hosts, independently of rotation participation. */
        internal fun lastKnownWindowIdOrNull(): Int? = lastKnownWindowId

        private const val RECEIVE_ON_REFRESH_RATE_CHANGED =
            "compose.ui:WindowStage.onRefreshRateChanged"
        private const val RECEIVE_ON_REFRESH_RATE_SOURCE_CHANGED =
            "compose.ui:WindowStage.onRefreshRateSourceChanged"
    }
}

internal enum class WindowStageEvent(val value: String) {
    SHOWN("SHOWN"),
    HIDDEN("HIDDEN"),
    RESUMED("RESUMED"),
    PAUSED("PAUSED"),
    ACTIVE("ACTIVE"),
    INACTIVE("INACTIVE");

    companion object {
        fun valueOfOrNull(value: String): WindowStageEvent? =
            WindowStageEvent.entries.find { it.value == value }
    }
}

internal val WindowStageEvent.isForeground
    get() = this == WindowStageEvent.SHOWN || 
            this == WindowStageEvent.RESUMED || 
            this == WindowStageEvent.ACTIVE || 
            this == WindowStageEvent.INACTIVE

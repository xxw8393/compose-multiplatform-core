/*
 * Copyright 2026-2026 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_setUiDvsyncSwitch
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.window.ComposeArkUIViewContainer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVarOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import platform.arkui.ArkUI_ContextHandle
import platform.arkui.OH_ArkUI_GetContextFromNapiValue

/** ArkUI UI DVSync is scoped by context, which can be shared by multiple CMP controllers. */
@OptIn(ExperimentalForeignApi::class)
private object UiDvsyncContextRegistry {
    private data class State(
        var ownerCount: Int = 0,
        var requestCount: Int = 0,
        var applied: Boolean = false,
    )

    // ArkUI lifecycle callbacks and Compose fling callbacks both run on the main thread.
    private val states = mutableMapOf<ArkUI_ContextHandle, State>()

    fun bind(handle: ArkUI_ContextHandle, pendingRequests: Int) {
        val state = states.getOrPut(handle) { State() }
        state.ownerCount++
        state.requestCount += pendingRequests
        reconcile(handle, state)
    }

    fun unbind(handle: ArkUI_ContextHandle, ownedRequests: Int) {
        val state = states[handle] ?: return
        state.requestCount = (state.requestCount - ownedRequests).coerceAtLeast(0)
        state.ownerCount = (state.ownerCount - 1).coerceAtLeast(0)
        reconcile(handle, state)
        if (state.ownerCount == 0 && state.requestCount == 0 && !state.applied) {
            states.remove(handle)
        }
    }

    fun acquire(handle: ArkUI_ContextHandle) {
        val state = states[handle] ?: return
        state.requestCount++
        reconcile(handle, state)
    }

    fun release(handle: ArkUI_ContextHandle) {
        val state = states[handle] ?: return
        if (state.requestCount <= 0) return
        state.requestCount--
        reconcile(handle, state)
    }

    private fun reconcile(handle: ArkUI_ContextHandle, state: State) {
        val enable = state.requestCount > 0
        if (state.applied == enable) return

        val result = androidx_compose_ui_arkui_utils_setUiDvsyncSwitch(handle, enable)
        if (result == 0) {
            state.applied = enable
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
internal class FusionRendererUiDvsyncLease {
    private var contextHandle: ArkUI_ContextHandle? = null
    private var requestCount = 0

    fun bindContext(uiContext: napi_value) {
        val newHandle = resolveArkUIContextHandle(uiContext)
        if (newHandle == null) {
            updateContextHandle(null)
            return
        }
        updateContextHandle(newHandle)
    }

    fun acquire() {
        requestCount++
        contextHandle?.let(UiDvsyncContextRegistry::acquire)
    }

    fun release() {
        if (requestCount <= 0) return
        requestCount--
        contextHandle?.let(UiDvsyncContextRegistry::release)
    }

    fun dispose() {
        updateContextHandle(null)
        requestCount = 0
    }

    private fun updateContextHandle(newHandle: ArkUI_ContextHandle?) {
        val oldHandle = contextHandle
        if (oldHandle == newHandle) return

        if (oldHandle != null) {
            UiDvsyncContextRegistry.unbind(oldHandle, requestCount)
        }
        contextHandle = newHandle
        if (newHandle != null) {
            UiDvsyncContextRegistry.bind(newHandle, requestCount)
        }
    }
}

internal object FusionRendererUiDvsyncStrategy : UiDvsyncStrategy {
    override fun acquireForFling(container: ComposeArkUIViewContainer): (() -> Unit)? {
        val fusionContext = container.rendererBackendContext as? FusionRendererContext ?: return null

        fusionContext.setUiDvsyncSwitchForFling(true)
        var released = false
        return {
            if (!released) {
                released = true
                fusionContext.setUiDvsyncSwitchForFling(false)
            }
        }
    }
}

internal fun fusionRendererSetRootFrameNode(
    controller: BasicArkUIViewController,
    _rootFrameNode: napi_value,
    uiContext: napi_value,
) {
    val container = controller as? ComposeArkUIViewContainer
    val context = container?.rendererBackendContext as? FusionRendererContext ?: return
    context.bindUiDvsyncContext(uiContext)
}

@OptIn(ExperimentalForeignApi::class)
private fun resolveArkUIContextHandle(uiContext: napi_value): ArkUI_ContextHandle? {
    return memScoped {
        val handleVar = alloc<COpaquePointerVar>()
        val result = OH_ArkUI_GetContextFromNapiValue(
            JsEnv.env(),
            uiContext,
            handleVar.ptr.reinterpret<CPointerVarOf<CPointer<cnames.structs.ArkUI_Context>>>(),
        )
        if (result == 0) {
            handleVar.ptr[0]?.reinterpret<cnames.structs.ArkUI_Context>()
        } else {
            null
        }
    }
}

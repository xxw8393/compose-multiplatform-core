/*
 * Copyright 2026-2026 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_setUiDvsyncSwitch
import androidx.compose.ui.graphics.kLog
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
internal class UiDvsyncContextRegistry(
    private val setUiDvsyncSwitch: (ArkUI_ContextHandle, Boolean) -> Int,
) {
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
        reconcile(handle, state, "context_bind")
    }

    fun unbind(handle: ArkUI_ContextHandle, ownedRequests: Int, reason: String) {
        val state = states[handle]
        if (state == null) {
            kLog.w("UiDvsync.ContextRegistry unbind skipped reason=missingContext source=$reason")
            return
        }
        if (ownedRequests > state.requestCount) {
            kLog.w(
                "UiDvsync.ContextRegistry request mismatch source=$reason " +
                    "ownedRequests=$ownedRequests contextRequests=${state.requestCount}"
            )
        }
        state.requestCount = (state.requestCount - ownedRequests).coerceAtLeast(0)
        state.ownerCount = (state.ownerCount - 1).coerceAtLeast(0)
        reconcile(handle, state, reason)
        if (state.ownerCount == 0 && state.requestCount == 0 && !state.applied) {
            states.remove(handle)
        }
    }

    fun acquire(handle: ArkUI_ContextHandle) {
        val state = states[handle]
        if (state == null) {
            kLog.w("UiDvsync.ContextRegistry acquire skipped reason=contextNotBound")
            return
        }
        state.requestCount++
        reconcile(handle, state, "fling_acquire")
    }

    fun release(handle: ArkUI_ContextHandle) {
        val state = states[handle]
        if (state == null || state.requestCount <= 0) {
            kLog.w("UiDvsync.ContextRegistry release skipped reason=noActiveRequest")
            return
        }
        state.requestCount--
        reconcile(handle, state, "fling_release")
    }

    private fun reconcile(handle: ArkUI_ContextHandle, state: State, reason: String) {
        val enable = state.requestCount > 0
        if (state.applied == enable) return

        val result = setUiDvsyncSwitch(handle, enable)
        if (result == 0) {
            state.applied = enable
            kLog.i(
                "UiDvsync.SystemApi stateChanged source=$reason enable=$enable " +
                    "requestCount=${state.requestCount} ownerCount=${state.ownerCount} result=0"
            )
        } else {
            kLog.w(
                "UiDvsync.SystemApi failed source=$reason enable=$enable " +
                    "requestCount=${state.requestCount} ownerCount=${state.ownerCount} result=$result"
            )
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
private val uiDvsyncContextRegistry = UiDvsyncContextRegistry(
    setUiDvsyncSwitch = ::androidx_compose_ui_arkui_utils_setUiDvsyncSwitch,
)

@OptIn(ExperimentalForeignApi::class)
internal class FusionRendererUiDvsyncLease(
    private val controllerId: Int,
    private val contextRegistry: UiDvsyncContextRegistry = uiDvsyncContextRegistry,
) {
    private var contextHandle: ArkUI_ContextHandle? = null
    private var requestCount = 0

    fun bindContext(uiContext: napi_value) {
        val result = resolveArkUIContextHandle(uiContext)
        val newHandle = result.handle
        if (newHandle == null) {
            bindContextHandle(null, "context_resolve_failed")
            kLog.w(
                "Scrollable.Fling.RootNodeBridge resolveContextFailed " +
                    "errorCode=${result.errorCode} controllerId=$controllerId"
            )
            return
        }
        bindContextHandle(newHandle, "context_rebind")
    }

    fun acquire() {
        requestCount++
        contextHandle?.let(contextRegistry::acquire)
    }

    fun release() {
        if (requestCount <= 0) {
            kLog.w("UiDvsync lease release skipped reason=noActiveRequest")
            return
        }
        requestCount--
        contextHandle?.let(contextRegistry::release)
    }

    fun dispose() {
        bindContextHandle(null, "surface_destroyed")
        requestCount = 0
    }

    internal fun bindContextHandle(
        newHandle: ArkUI_ContextHandle?,
        reason: String = "context_rebind",
    ) {
        val oldHandle = contextHandle
        if (oldHandle == newHandle) return

        if (oldHandle != null) {
            contextRegistry.unbind(oldHandle, requestCount, reason)
        }
        contextHandle = newHandle
        if (newHandle != null) {
            contextRegistry.bind(newHandle, requestCount)
        }
        if (oldHandle != null && newHandle != null) {
            kLog.i(
                "UiDvsync context rebound requestCount=$requestCount controllerId=$controllerId"
            )
        }
    }
}

internal object FusionRendererUiDvsyncStrategy : UiDvsyncStrategy {
    override fun acquireForFling(container: ComposeArkUIViewContainer): (() -> Unit)? {
        val backendContext = container.rendererBackendContext
        val fusionContext = backendContext as? FusionRendererContext
        if (fusionContext == null) {
            kLog.w(
                "Scrollable.Fling.FusionDispatcher skipped reason=noFusionContext " +
                    "controllerId=${container.hashCode()} " +
                    "backendContextPresent=${backendContext != null}"
            )
            return null
        }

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
    val context = container?.rendererBackendContext as? FusionRendererContext
    if (context == null) {
        kLog.w("Scrollable.Fling.RootNodeBridge skipped reason=noFusionContext")
        return
    }
    context.bindUiDvsyncContext(uiContext)
}

@OptIn(ExperimentalForeignApi::class)
private data class ArkUIContextHandleResult(
    val handle: ArkUI_ContextHandle?,
    val errorCode: Int,
)

@OptIn(ExperimentalForeignApi::class)
private fun resolveArkUIContextHandle(uiContext: napi_value): ArkUIContextHandleResult {
    return memScoped {
        val handleVar = alloc<COpaquePointerVar>()
        val result = OH_ArkUI_GetContextFromNapiValue(
            JsEnv.env(),
            uiContext,
            handleVar.ptr.reinterpret<CPointerVarOf<CPointer<cnames.structs.ArkUI_Context>>>(),
        )
        ArkUIContextHandleResult(
            handle = if (result == 0) {
                handleVar.ptr[0]?.reinterpret<cnames.structs.ArkUI_Context>()
            } else {
                null
            },
            errorCode = result,
        )
    }
}

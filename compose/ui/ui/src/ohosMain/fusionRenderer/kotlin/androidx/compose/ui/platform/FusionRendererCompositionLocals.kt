/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.arkui.ArkUIView
import androidx.compose.ui.window.ComposeArkUIViewContainer
import org.jetbrains.skia.OhosImageInteropSession
import org.jetbrains.skiko.ExperimentalSkikoApi
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * Read-only window into fusion-renderer backend state.
 * The single instance lives in [ComposeArkUIViewContainer.rendererBackendContext];
 * in skia mode it is null.
 */
interface FusionRendererState {
    val enableCApi: Boolean
    val renderNodeId: Int?
    val frameMgrInitialized: Boolean
}

internal val ComposeArkUIViewContainer.fusionState: FusionRendererState?
    get() = rendererBackendContext as? FusionRendererState

interface FrameManager {
    fun postFrameCallback()
    fun enableFrameCallback(id: Int)
    fun disableFrameCallback(id: Int)
    fun buildArkUIView(view: ArkUIView)
    fun buildNativeView(): napi_value
    fun onDispose()
}

internal val LocalFrameManager = staticCompositionLocalOf<FrameManager> {
    error("LocalFrameManager not provided")
}

internal val LocalEnableCApi = staticCompositionLocalOf<Boolean> { false }

internal val LocalRootNodeId = staticCompositionLocalOf<Int> { -1 }

@OptIn(ExperimentalComposeUiApi::class, ExperimentalSkikoApi::class)
@Composable
internal fun ProvideFusionRendererLocals(
    container: ComposeArkUIViewContainer,
    content: @Composable () -> Unit
) {
    val fusionState = container.fusionState
    if (fusionState != null) {
        val context = container.rendererBackendContext as? FusionRendererContext
        CompositionLocalProvider(
            LocalFrameManager provides requireNotNull(context?.frameMgr) {
                "frameMgr is not initialized in FusionRendererContext"
            },
            LocalRootNodeId provides requireNotNull(fusionState.renderNodeId) {
                "renderNodeId is not initialized in FusionRendererContext"
            },
            LocalEnableCApi provides fusionState.enableCApi,
            LocalOhosImageInteropSession provides OhosImageInteropSession.Unsupported,
        ) {
            content()
        }
    } else {
        content()
    }
}

/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.interop

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.arkui.ArkUIView
import androidx.compose.ui.arkui.nestedscroll.findArkUINestedScrollConnection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.interop.arkc.ArkUINativeView
import androidx.compose.ui.interop.arkc.ArkUINativeViewRenderNode
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.platform.InteropViewExtraParams
import androidx.compose.ui.platform.InteropViewStrategy
import androidx.compose.ui.platform.LocalArkUIViewController
import androidx.compose.ui.platform.NativeInteropExtraParams
import androidx.compose.ui.platform.fusionState
import androidx.compose.ui.window.ComposeArkUIViewContainer

internal class FusionInteropViewStrategy : InteropViewStrategy {

    @Composable
    override fun ArkUIViewInterop(
        name: String,
        modifier: Modifier,
        parameter: JsObject,
        update: (JsObject) -> Unit,
        background: Color,
        onRelease: (ArkUIView) -> Unit,
        interactive: Boolean,
        extraParams: InteropViewExtraParams
    ) {
        if (useStacked()) {
            InternalArkUIView(
                name = name, modifier = modifier, parameter = parameter,
                update = update, background = background,
                updater = extraParams.updater, onCreate = extraParams.onCreate,
                onRelease = onRelease, interactive = interactive,
                adaptiveParams = extraParams.adaptiveParams,
                tag = extraParams.tag, container = extraParams.container
            )
        } else {
            // Nested-scroll connection is opt-in via `Modifier.arkUINestedScroll(connection)` —
            // the fusion strategy is the only consumer, so the extraction stays here rather than
            // leaking through `InteropViewExtraParams`. Skia strategy ignores the modifier element.
            InternalArkUIViewRenderNode(
                name = name, modifier = modifier, parameter = parameter,
                update = update, background = background,
                onRelease = onRelease, interactive = interactive,
                adaptiveParams = extraParams.adaptiveParams,
                tag = extraParams.tag, stopPropagation = extraParams.stopPropagation,
                nestedScrollConnection = modifier.findArkUINestedScrollConnection()
            )
        }
    }

    @Composable
    override fun ArkUINativeViewInterop(
        factory: () -> ArkUINativeView,
        modifier: Modifier,
        update: (ArkUINativeView) -> Unit,
        background: Color,
        onRelease: (ArkUINativeView) -> Unit,
        interactive: Boolean,
        extraParams: NativeInteropExtraParams
    ) {
        if (useStacked()) {
            androidx.compose.ui.interop.arkc.ArkUINativeView(
                factory = factory, modifier = modifier,
                update = update, background = background,
                onRelease = onRelease, interactive = interactive,
                container = extraParams.container
            )
        } else {
            ArkUINativeViewRenderNode(
                factory = factory, modifier = modifier,
                update = update, background = background,
                onRelease = onRelease, interactive = interactive,
                stopPropagation = extraParams.stopPropagation,
                nestedScrollConnection = modifier.findArkUINestedScrollConnection()
            )
        }
    }

    @Composable
    private fun useStacked(): Boolean {
        val container = LocalArkUIViewController.current as? ComposeArkUIViewContainer
            ?: return true
        val enableCApi = container.fusionState?.enableCApi ?: false
        return enableCApi && container.harmonyApiVersion < 22
    }
}

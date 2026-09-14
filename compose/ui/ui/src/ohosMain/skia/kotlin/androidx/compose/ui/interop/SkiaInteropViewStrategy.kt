/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.interop

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.arkui.ArkUIView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.interop.arkc.ArkUINativeView
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.platform.InteropViewExtraParams
import androidx.compose.ui.platform.InteropViewStrategy
import androidx.compose.ui.platform.NativeInteropExtraParams

internal class SkiaInteropViewStrategy : InteropViewStrategy {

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
        InternalArkUIView(
            name = name, modifier = modifier, parameter = parameter,
            update = update, background = background,
            updater = extraParams.updater, onCreate = extraParams.onCreate,
            onRelease = onRelease, interactive = interactive,
            adaptiveParams = extraParams.adaptiveParams,
            tag = extraParams.tag, container = extraParams.container
        )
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
        androidx.compose.ui.interop.arkc.ArkUINativeView(
            factory = factory, modifier = modifier,
            update = update, background = background,
            onRelease = onRelease, interactive = interactive,
            container = extraParams.container
        )
    }
}

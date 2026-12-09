/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:Suppress("FunctionName")
@file:OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)

package androidx.compose.ui.test.launcher

import androidx.compose.ui.test.OhosComputationTestRegistry
import androidx.compose.ui.test.expectedRendererBackendId
import androidx.compose.ui.test.expectedRendererBackendName
import androidx.compose.ui.test.ohosClearInAppTestResults
import androidx.compose.ui.test.ohosRecordInAppTestResult
import androidx.compose.ui.test.runUiFoundationTests
import androidx.compose.ui.test.shouldRunUiFoundationTests
import androidx.compose.ui.window.ComposeArkUIViewController
import kotlin.experimental.ExperimentalNativeApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.coroutines.initMainHandler
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

// Re-export the in-app test entry point for the launcher HAP.
// The original InAppTestArkUIViewController is in :compose:ui:ui's ohosArm64Main,
// but @CName functions from dependency klibs are not re-exported when a different
// module produces the shared library. This forwarding declaration ensures the
// symbol exists in libkn.so for napi_init.cpp to call.

@CName("InAppTestArkUIViewController")
fun InAppTestArkUIViewController(env: napi_env): napi_value? {
    initMainHandler(env)
    // Run in-app Compose UI foundation API checks only when the ui module is selected.
    if (shouldRunUiFoundationTests()) {
        // Results are stored through the shared in-app result helpers for NAPI access.
        runUiFoundationTests()
        ohosRecordInAppTestResult(
            "render_backend.${expectedRendererBackendName()}",
            getRendererTypeIdForArkUIViewController() == expectedRendererBackendId()
        )
        val visualCase = OhosRenderingVisualTestCatalog.activeCase
        val skiaParallelRendering =
            visualCase.skiaParallelRendering && expectedRendererBackendName() == "skia"
        return ComposeArkUIViewController(env, configure = {
            this.skiaParallelRendering = skiaParallelRendering
        }) {
            RealRenderingTestContent()
        }
    } else {
        ohosClearInAppTestResults()
    }
    return null
}

@CName("LtpoDemoArkUIViewController")
fun LtpoDemoArkUIViewController(env: napi_env): napi_value {
    initMainHandler(env)
    return ComposeArkUIViewController(env) { LtpoVotingTestContent() }
}

@CName("androidx_compose_ui_arkui_ArkUIViewController_getRendererTypeId")
fun getRendererTypeIdForArkUIViewController(): Int = expectedRendererBackendId()

@CName("OHOS_RenderBackend_getId")
fun OHOS_RenderBackend_getId(): Int = expectedRendererBackendId()

@CName("OHOS_RenderBackend_getName")
fun OHOS_RenderBackend_getName(): CPointer<ByteVar>? =
    OhosComputationTestRegistry.copyToCString(expectedRendererBackendName())

private var renderingVisualExternalImageBytes = ByteArray(0)
private var renderingVisualMediaResourceId = 0

@CName("OHOS_RenderingVisualTest_setExternalImageBytes")
fun OHOS_RenderingVisualTest_setExternalImageBytes(bytes: CPointer<ByteVar>?, size: Int) {
    renderingVisualExternalImageBytes = if (bytes != null && size > 0) {
        bytes.readBytes(size)
    } else {
        ByteArray(0)
    }
}

@CName("OHOS_RenderingVisualTest_setMediaResourceId")
fun OHOS_RenderingVisualTest_setMediaResourceId(resId: Int) {
    renderingVisualMediaResourceId = resId
}

internal fun renderingVisualExternalImageBytes(): ByteArray = renderingVisualExternalImageBytes

internal fun renderingVisualMediaResourceId(): Int = renderingVisualMediaResourceId

/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.call
import androidx.compose.ui.napi.nApiValue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * Common LTPO bridge for renderer backends that provide ArkTS RenderFrameManager.
 *
 * FusionRenderer already passes RenderFrameManager for render-node frame dispatch. SkiaRenderer
 * passes the same manager only for LTPO frame-rate voting.
 */
@OptIn(ExperimentalForeignApi::class)
internal class OhosLtpoFrameRateController(private var instance: napi_ref?) {
    fun setHostActive(active: Boolean) {
        instance?.call("setHostActive", active.nApiValue())
    }

    fun voteTouchFrameRate(active: Boolean) {
        instance?.call("voteTouchFrameRate", active.nApiValue())
    }

    fun voteTranslateVelocity(pxPerSecond: Float, densityScale: Float) {
        if (OhosLtpoDiagnostics.LOG_ENABLED) {
            kLog.i(
                "CMP_LTPO OhosLtpoFrameRateController.voteTranslateVelocity pxPerSecond=$pxPerSecond",
                "densityScale=$densityScale",
            )
        }
        instance?.call("voteTranslateVelocity", pxPerSecond.nApiValue(), densityScale.nApiValue())
    }

    fun voteAnimateFrameRate(frameRate: Int) {
        if (OhosLtpoDiagnostics.LOG_ENABLED) {
            kLog.i("CMP_LTPO_ANIM OhosLtpoFrameRateController.voteAnimateFrameRate fps=$frameRate")
        }
        instance?.call("voteAnimateFrameRate", frameRate.nApiValue())
    }

    fun voteBusinessFrameRate(frameRate: Int) {
        instance?.call("voteBusinessFrameRate", frameRate.nApiValue())
    }

    fun disposeReference() {
        JsEnv.deleteReference(instance)
        instance = null
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun napi_value.asOhosLtpoFrameRateController(): OhosLtpoFrameRateController =
    OhosLtpoFrameRateController(JsEnv.createReference(this))

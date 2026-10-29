/*
 * Use of this source code is governed by the Apache 2.0 license.
 */

package androidx.compose.ui.platform.accessibility

import androidx.compose.ui.Modifier
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_nodeHandleFromNapiValue
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.call
import androidx.compose.ui.semantics.semantics
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ref

/**
 * Shared ArkUIView ExportTree wiring for Skia stacked and Fusion RenderNode paths.
 */
internal object AccessibilityExportTreeInterop {
    fun placeholderSemanticsModifier(interopInstanceId: Long): Modifier {
        if (!AccessibilityExportTreeBindingManager.affectsSemanticsTree()) {
            return Modifier
        }
        return Modifier.semantics(mergeDescendants = false) {
            accessibilityExportTreeToken(AccessibilityExportTreeToken(interopInstanceId))
        }
    }

    fun registerExportedRootFromArkUIView(
        composeId: String,
        interopInstanceId: Long,
        jsArkUIViewRef: napi_ref?,
    ) {
        if (!AccessibilityExportTreeBindingManager.affectsSemanticsTree()) return
        if (composeId.isEmpty()) {
            kLog.w(
                "ComposeA11y:",
                "ExportTree register skip empty composeId instance=$interopInstanceId",
            )
            return
        }
        if (jsArkUIViewRef == null) {
            kLog.w(
                "ComposeA11y:",
                "ExportTree register skip null jsRef composeId=$composeId instance=$interopInstanceId",
            )
            return
        }
        val frameNode = try {
            jsArkUIViewRef.call("getFrameNode")
        } catch (t: Throwable) {
            kLog.w("ComposeA11y:", "ExportTree getFrameNode failed: ${t.message}")
            null
        }
        if (frameNode == null) {
            kLog.w(
                "ComposeA11y:",
                "ExportTree getFrameNode null composeId=$composeId instance=$interopInstanceId " +
                    "(Skia ArkUIView.ets must expose getFrameNode)",
            )
            return
        }
        val handle = androidx_compose_ui_arkui_utils_nodeHandleFromNapiValue(JsEnv.env(), frameNode)
        if (handle == null) {
            kLog.w(
                "ComposeA11y:",
                "ExportTree nodeHandleFromNapiValue null composeId=$composeId instance=$interopInstanceId",
            )
            return
        }
        AccessibilityExportTreeBindingManager.registerExportedRoot(
            composeId = composeId,
            interopInstanceId = interopInstanceId,
            exportedRoot = handle,
        )
    }

    fun release(interopInstanceId: Long) {
        AccessibilityExportTreeBindingManager.releaseInteropInstance(interopInstanceId)
    }
}

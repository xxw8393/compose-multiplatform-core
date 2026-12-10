/*
 * Use of this source code is governed by the Apache 2.0 license.
 */

package androidx.compose.ui.platform.accessibility

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import kotlinx.atomicfu.atomic
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_accessibilityExportTreeSupported
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_bindAccessibilityExportTree
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_unbindAccessibilityExportTree

/**
 * Marks an ArkUIView placeholder [androidx.compose.ui.semantics.SemanticsNode] as an ExportTree
 * insertion point. [interopInstanceId] correlates the placeholder with the native exportedRoot.
 */
internal data class AccessibilityExportTreeToken(
    val interopInstanceId: Long,
)

internal val AccessibilityExportTreeTokenKey =
    SemanticsPropertyKey<AccessibilityExportTreeToken>(
        name = "AccessibilityExportTreeToken",
        mergePolicy = { parentValue, _ -> parentValue },
    )

internal fun SemanticsPropertyReceiver.accessibilityExportTreeToken(token: AccessibilityExportTreeToken) {
    this[AccessibilityExportTreeTokenKey] = token
}

private val nextExportTreeInstanceId = atomic(1L)

internal fun nextAccessibilityExportTreeInstanceId(): Long = nextExportTreeInstanceId.getAndIncrement()

internal enum class AccessibilityExportTreeBindingState {
    Waiting,
    Binding,
    Bound,
    Failed,
    Unbinding,
}

internal class AccessibilityExportTreeBindingRecord(
    val composeId: String,
    val interopInstanceId: Long,
) {
    var placeholderElementId: Long? = null
    var exportedRoot: COpaquePointer? = null
    /** True after a successful platform Bind (owner+bindId); Unbind uses the same pair. */
    var platformBound: Boolean = false
    /** True when Bound via [accessibilityExportTreeBindDebugMode] stub (no native Bind). */
    var usedDebugStub: Boolean = false
    var state: AccessibilityExportTreeBindingState = AccessibilityExportTreeBindingState.Waiting
    var mediator: AccessibilityMediator? = null
}

/**
 * Joins owner (via [composeId] → NodeHandle registry), bindId (placeholder SemanticsNode.id),
 * and exportedRoot (ArkUI FrameNode handle). Calls platform Bind only when all three are ready.
 * When OS symbols are missing: production skips Bind; [accessibilityExportTreeBindDebugMode]
 * simulates Bound for CMP-side verification.
 */
internal object AccessibilityExportTreeBindingManager {
    private val recordsByInstanceId = mutableMapOf<Long, AccessibilityExportTreeBindingRecord>()
    private val boundBindIdsByComposeId = mutableMapOf<String, MutableSet<Int>>()
    private val platformSupported: Boolean by lazy {
        androidx_compose_ui_arkui_utils_accessibilityExportTreeSupported() != 0
    }

    fun isPlatformBindSupported(): Boolean = platformSupported

    fun isBindDebugMode(): Boolean = accessibilityExportTreeBindDebugMode

    /**
     * Only OS Bind or the debug stub mutate the semantics tree. With neither, insert no
     * placeholder — same as before ExportTree existed.
     */
    fun affectsSemanticsTree(): Boolean = platformSupported || accessibilityExportTreeBindDebugMode

    fun registerExportedRoot(
        composeId: String,
        interopInstanceId: Long,
        exportedRoot: COpaquePointer?,
    ) {
        if (exportedRoot == null) {
            kLog.w("ComposeA11y:", "ExportTree registerExportedRoot null root instance=$interopInstanceId")
            return
        }
        val record = recordsByInstanceId.getOrPut(interopInstanceId) {
            AccessibilityExportTreeBindingRecord(composeId, interopInstanceId)
        }
        if (record.composeId != composeId && composeId.isNotEmpty()) {
            // Rare controller id churn; keep binding keyed by instance.
            kLog.d(
                "ComposeA11y:",
                "ExportTree registerExportedRoot composeId change instance=$interopInstanceId " +
                    "${record.composeId} -> $composeId",
            )
        }
        record.exportedRoot = exportedRoot
        // Allow retry after a previous Failed (e.g. owner not ready yet).
        if (record.state == AccessibilityExportTreeBindingState.Failed) {
            record.state = AccessibilityExportTreeBindingState.Waiting
        }
        if (accessibilityExportTreeBindDebugMode && record.placeholderElementId == null) {
            kLog.d(
                "ComposeA11y:",
                "ExportTree root ready, waiting bindId instance=$interopInstanceId composeId=$composeId",
            )
        }
        tryBind(record)
    }

    fun syncPlaceholderFromSemantics(
        composeId: String,
        interopInstanceId: Long,
        bindId: Int,
        mediator: AccessibilityMediator,
    ) {
        if (bindId <= 0) return
        val record = recordsByInstanceId.getOrPut(interopInstanceId) {
            AccessibilityExportTreeBindingRecord(composeId, interopInstanceId)
        }
        record.mediator = mediator
        val previous = record.placeholderElementId
        val newId = bindId.toLong()
        if (previous != null && previous != newId && record.state == AccessibilityExportTreeBindingState.Bound) {
            // Semantics id changed (rebuild): unbind old slot then wait for rebind.
            unbindRecord(record, keepWaiting = true)
        }
        record.placeholderElementId = newId
        if (record.state == AccessibilityExportTreeBindingState.Failed) {
            record.state = AccessibilityExportTreeBindingState.Waiting
        }
        if (accessibilityExportTreeBindDebugMode &&
            record.exportedRoot == null &&
            previous == null
        ) {
            kLog.d(
                "ComposeA11y:",
                "ExportTree bindId=$bindId ready, waiting FrameNode instance=$interopInstanceId " +
                    "composeId=$composeId",
            )
        }
        tryBind(record)
    }

    /**
     * Retry Waiting/Failed records that already have bindId + exportedRoot
     * (owner may have appeared after an earlier Failed Bind).
     */
    fun retryPendingBinds(composeId: String) {
        if (!affectsSemanticsTree()) return
        if (composeId.isEmpty()) return
        recordsByInstanceId.values.forEach { record ->
            if (record.composeId != composeId) return@forEach
            if (record.state != AccessibilityExportTreeBindingState.Waiting &&
                record.state != AccessibilityExportTreeBindingState.Failed
            ) {
                return@forEach
            }
            if (record.placeholderElementId == null || record.exportedRoot == null) return@forEach
            if (record.state == AccessibilityExportTreeBindingState.Failed) {
                record.state = AccessibilityExportTreeBindingState.Waiting
            }
            tryBind(record)
        }
    }

    fun clearPlaceholder(interopInstanceId: Long) {
        val record = recordsByInstanceId[interopInstanceId] ?: return
        unbindRecord(record, keepWaiting = false)
        recordsByInstanceId.remove(interopInstanceId)
    }

    fun releaseInteropInstance(interopInstanceId: Long) {
        clearPlaceholder(interopInstanceId)
    }

    fun clearMediator(mediator: AccessibilityMediator) {
        recordsByInstanceId.values.forEach { record ->
            if (record.mediator === mediator) {
                record.mediator = null
            }
        }
    }

    fun unbindAllForComposeId(composeId: String) {
        val targets = recordsByInstanceId.values.filter { it.composeId == composeId }
        targets.forEach {
            it.mediator?.providerUnregistered = true
            unbindRecord(it, keepWaiting = false)
        }
        recordsByInstanceId.keys.filter { id ->
            recordsByInstanceId[id]?.composeId == composeId
        }.toList().forEach { recordsByInstanceId.remove(it) }
        boundBindIdsByComposeId.remove(composeId)
    }

    fun isBoundBindId(composeId: String, bindId: Int): Boolean =
        boundBindIdsByComposeId[composeId]?.contains(bindId) == true

    fun boundBindIds(composeId: String): Set<Int> =
        boundBindIdsByComposeId[composeId]?.toSet().orEmpty()

    fun isExportTreePlaceholderUnbound(composeId: String, semanticsNodeId: Int, hasToken: Boolean): Boolean {
        if (!hasToken) return false
        return !isBoundBindId(composeId, semanticsNodeId)
    }

    /**
     * Debug verification: Bound placeholder may take focus so walk order can be checked
     * without OS entering the native subtree.
     */
    fun isDebugFocusablePlaceholder(composeId: String, semanticsNodeId: Int, hasToken: Boolean): Boolean {
        if (!hasToken) return false
        if (!accessibilityExportTreeBindDebugMode) return false
        if (!accessibilityExportTreeDebugFocusablePlaceholder) return false
        return isBoundBindId(composeId, semanticsNodeId)
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun tryBind(record: AccessibilityExportTreeBindingRecord) {
        if (record.state == AccessibilityExportTreeBindingState.Bound ||
            record.state == AccessibilityExportTreeBindingState.Binding ||
            record.state == AccessibilityExportTreeBindingState.Unbinding
        ) {
            return
        }
        val bindId = record.placeholderElementId ?: return
        val exportedRoot = record.exportedRoot ?: return
        if (!platformSupported) {
            if (accessibilityExportTreeBindDebugMode) {
                markBoundAsDebugStub(record, bindId)
                return
            }
            if (record.state != AccessibilityExportTreeBindingState.Failed) {
                kLog.d(
                    "ComposeA11y:",
                    "ExportTree Bind skipped (OS unsupported) composeId=${record.composeId} bindId=$bindId",
                )
            }
            record.state = AccessibilityExportTreeBindingState.Failed
            return
        }

        record.state = AccessibilityExportTreeBindingState.Binding
        record.usedDebugStub = false
        val errorCode = memScoped {
            androidx_compose_ui_arkui_utils_bindAccessibilityExportTree(
                record.composeId.cstr.ptr,
                bindId,
                exportedRoot,
            )
        }

        if (errorCode == 0) {
            record.platformBound = true
            record.state = AccessibilityExportTreeBindingState.Bound
            boundBindIdsByComposeId
                .getOrPut(record.composeId) { mutableSetOf() }
                .add(bindId.toInt())
            kLog.d(
                "ComposeA11y:",
                "ExportTree Bound composeId=${record.composeId} bindId=$bindId instance=${record.interopInstanceId}",
            )
            record.mediator?.onAccessibilityExportTreeBindingChanged(bindId.toInt(), bound = true)
        } else {
            record.platformBound = false
            record.state = AccessibilityExportTreeBindingState.Failed
            kLog.w(
                "ComposeA11y:",
                "ExportTree Bind failed composeId=${record.composeId} bindId=$bindId code=$errorCode",
            )
        }
    }

    private fun markBoundAsDebugStub(record: AccessibilityExportTreeBindingRecord, bindId: Long) {
        record.state = AccessibilityExportTreeBindingState.Binding
        record.platformBound = false
        record.usedDebugStub = true
        record.state = AccessibilityExportTreeBindingState.Bound
        boundBindIdsByComposeId
            .getOrPut(record.composeId) { mutableSetOf() }
            .add(bindId.toInt())
        kLog.w(
            "ComposeA11y:",
            "ExportTree Bound DEBUG-stub composeId=${record.composeId} bindId=$bindId " +
                "instance=${record.interopInstanceId} (OS Bind unsupported; " +
                "set accessibilityExportTreeBindDebugMode=false after real OS API)",
        )
        record.mediator?.onAccessibilityExportTreeBindingChanged(bindId.toInt(), bound = true)
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun unbindRecord(record: AccessibilityExportTreeBindingRecord, keepWaiting: Boolean) {
        val bindId = record.placeholderElementId
        val wasBound =
            record.state == AccessibilityExportTreeBindingState.Bound ||
                record.platformBound ||
                record.usedDebugStub
        if (wasBound) {
            record.state = AccessibilityExportTreeBindingState.Unbinding
            if (record.platformBound && bindId != null) {
                val code = memScoped {
                    androidx_compose_ui_arkui_utils_unbindAccessibilityExportTree(
                        record.composeId.cstr.ptr,
                        bindId,
                    )
                }
                if (code != 0) {
                    kLog.w(
                        "ComposeA11y:",
                        "ExportTree Unbind failed code=$code composeId=${record.composeId} bindId=$bindId",
                    )
                }
            } else if (record.usedDebugStub) {
                kLog.d(
                    "ComposeA11y:",
                    "ExportTree UnBind DEBUG-stub composeId=${record.composeId} bindId=$bindId",
                )
            }
            record.platformBound = false
            record.usedDebugStub = false
            if (bindId != null) {
                boundBindIdsByComposeId[record.composeId]?.remove(bindId.toInt())
                record.mediator?.onAccessibilityExportTreeBindingChanged(bindId.toInt(), bound = false)
            }
        }
        record.state = AccessibilityExportTreeBindingState.Waiting
        if (!keepWaiting) {
            record.placeholderElementId = null
            record.exportedRoot = null
            record.mediator = null
        }
    }
}

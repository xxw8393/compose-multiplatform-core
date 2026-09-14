/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.arkui.window

import androidx.annotation.RestrictTo
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_isPageDpiAvailable
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_notifyPageDpi
import androidx.compose.ui.graphics.kLog
import kotlin.concurrent.Volatile
import kotlinx.coroutines.delay

/**
 * Page-level DPI notification for HarmonyOS.
 *
 * Delegates `OH_AbilityRuntime_ApplicationContextNotifyPageChanged` to C++
 * (`page_dpi_notifier.cpp`). On API &lt; 23 the CAPI is absent and calls are no-ops.
 *
 * Multi-pane skip is counted here so Navigation can suppress notifies without native
 * round-trips. Skip begin/end must run on the Compose main thread.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
object PageDpiNotifier {

    private const val TAG = "PageDpiNotifier"

    /** Local codes from [page_dpi_notifier.cpp]; system AbilityRuntime codes are >= 0. */
    private const val RESULT_OK = 0
    private const val RESULT_UNAVAILABLE = -1
    private const val RESULT_INVALID_PAGE = -2
    private const val RESULT_WINDOW_NOT_READY = -3

    @Volatile
    private var multiPaneSkipCount: Int = 0

    /**
     * Latest status line for acceptance/debug UI when hilog is filtered.
     * Does not affect CAPI or navigation.
     */
    @Volatile
    var lastNotifyLog: String? = null
        private set

    val isAvailable: Boolean
        get() = androidx_compose_ui_arkui_utils_isPageDpiAvailable() != 0

    fun beginMultiPaneSkip(reason: String) {
        multiPaneSkipCount++
        lastNotifyLog = "[$TAG] skip notify: $reason"
        kLog.d(lastNotifyLog)
    }

    fun endMultiPaneSkip() {
        multiPaneSkipCount = (multiPaneSkipCount - 1).coerceAtLeast(0)
    }

    fun recordSkip(reason: String) {
        lastNotifyLog = "[$TAG] skip notify: $reason"
        kLog.d(lastNotifyLog)
    }

    fun notifyPageChanged(pageName: String) {
        if (multiPaneSkipCount > 0) {
            lastNotifyLog =
                "[$TAG] skip notify: two-pane scene active, ignored pageName=$pageName"
            kLog.d(lastNotifyLog)
            return
        }
        if (!isAvailable) return
        if (pageName.isBlank()) {
            lastNotifyLog = "[$TAG] skip notify: empty pageName"
            kLog.w(lastNotifyLog)
            return
        }
        logNotifyResult(
            pageName,
            androidx_compose_ui_arkui_utils_notifyPageDpi(
                pageName,
                pageName.encodeToByteArray().size,
            ),
        )
    }

    /** Like [notifyPageChanged], but retries while C++ reports windowId not ready (-3). */
    suspend fun notifyPageChangedWhenWindowReady(
        pageName: String,
        maxAttempts: Int = 10,
        delayMs: Long = 50L,
    ) {
        if (!isAvailable) return
        if (pageName.isBlank()) {
            lastNotifyLog = "[$TAG] skip notify: empty pageName"
            kLog.w(lastNotifyLog)
            return
        }
        val pageNameLength = pageName.encodeToByteArray().size
        repeat(maxAttempts) { attempt ->
            if (multiPaneSkipCount > 0) {
                lastNotifyLog =
                    "[$TAG] skip notify: two-pane scene active, ignored pageName=$pageName"
                kLog.d(lastNotifyLog)
                return
            }
            val result = androidx_compose_ui_arkui_utils_notifyPageDpi(pageName, pageNameLength)
            if (result != RESULT_WINDOW_NOT_READY) {
                logNotifyResult(pageName, result)
                return
            }
            if (attempt == 0) {
                lastNotifyLog = "[$TAG] windowId not ready, retrying… pageName=$pageName"
                kLog.d(lastNotifyLog)
            }
            delay(delayMs)
        }
        lastNotifyLog =
            "[$TAG] skip notify: windowId unavailable after $maxAttempts attempts, pageName=$pageName"
        kLog.w(lastNotifyLog)
    }

    private fun logNotifyResult(pageName: String, result: Int) {
        lastNotifyLog = when (result) {
            RESULT_OK -> "[$TAG] notify ok: pageName=$pageName"
            RESULT_UNAVAILABLE -> "[$TAG] CAPI unavailable (API < 23)"
            RESULT_INVALID_PAGE -> "[$TAG] skip notify: invalid pageName"
            RESULT_WINDOW_NOT_READY -> "[$TAG] skip notify: windowId not ready, pageName=$pageName"
            else -> "[$TAG] notify failed: code=$result pageName=$pageName"
        }
        if (result == RESULT_OK) {
            kLog.d(lastNotifyLog)
        } else {
            kLog.w(lastNotifyLog)
        }
    }
}

/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.ui.graphics.kLog
import androidx.navigation3.runtime.NavEntry

internal class FullScreenPageResolver(
    private val config: SplitModeConfig
) {
    private val fullScreenPageSet: Set<String> by lazy {
        val homePage = config.homePage
        val raw = config.fullScreenPages
        val filtered = if (homePage != null) {
            raw.filter { normalizeFullScreenPageName(it) != normalizeFullScreenPageName(homePage) }
        } else {
            raw
        }
        val deduped = filtered.map { normalizeFullScreenPageName(it) }.toSet()

        if (raw.size != deduped.size + (if (homePage != null && raw.any {
                normalizeFullScreenPageName(it) == normalizeFullScreenPageName(homePage)
            }) 1 else 0)) {
            kLog.w(
                "$TAG: normalized fullScreenPages after removing duplicates/homePage, " +
                    "homePage=$homePage, fullScreenPages=$deduped"
            )
        }
        deduped
    }

    fun isFullScreenPage(pageKey: String): Boolean {
        return normalizeFullScreenPageName(pageKey) in fullScreenPageSet
    }

    fun <T : Any> isFullScreenEntry(entry: NavEntry<T>): Boolean {
        return isFullScreenPage(entry.pageName())
    }

    companion object {
        private const val TAG = "FullScreenPageResolver"
    }
}

private fun normalizeFullScreenPageName(value: String): String {
    return value.trim().lowercase()
}

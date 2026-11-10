/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator

internal const val HOME_PAGE_NODE_COUNT_THRESHOLD = 100
internal const val HOME_PAGE_DEPTH_THRESHOLD = 30

internal interface SplitModePageComplexityDelegate {
    @Composable
    fun <T : Any> rememberNavEntryDecorator(): NavEntryDecorator<T>
}

@Immutable
internal data class PageSemanticsComplexity(
    val nodeCount: Int,
    val depth: Int,
)

internal val SplitModePageIdKey = SemanticsPropertyKey<String>("SplitModePageId")
internal val SplitModePageNameKey = SemanticsPropertyKey<String>("SplitModePageName")

internal var SemanticsPropertyReceiver.splitModePageId by SplitModePageIdKey
internal var SemanticsPropertyReceiver.splitModePageName by SplitModePageNameKey

internal object SplitModePageComplexityRegistry {
    private val complexityByPageId = mutableStateMapOf<String, PageSemanticsComplexity>()

    fun get(pageId: String): PageSemanticsComplexity? = complexityByPageId[pageId]

    fun update(pageId: String, complexity: PageSemanticsComplexity) {
        val previous = complexityByPageId[pageId]
        if (previous != complexity) {
            complexityByPageId[pageId] = complexity
        }
    }

    fun remove(pageId: String) {
        complexityByPageId.remove(pageId)
    }
}

internal object SplitModePageComplexityDelegates {
    var delegate: SplitModePageComplexityDelegate? = null
}

internal fun splitModePageId(contentKey: Any, pageName: String = generatePageName(contentKey)): String {
    return "$pageName::$contentKey"
}

internal fun <T : Any> splitModePageId(entry: NavEntry<T>): String {
    return splitModePageId(entry.contentKey, entry.pageName())
}

@Composable
internal fun <T : Any> rememberSplitModePageComplexityNavEntryDecorator(): NavEntryDecorator<T>? {
    return SplitModePageComplexityDelegates.delegate?.rememberNavEntryDecorator()
}

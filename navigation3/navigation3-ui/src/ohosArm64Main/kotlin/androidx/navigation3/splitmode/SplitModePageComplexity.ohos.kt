/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSemanticsOwner
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.navigation3.runtime.NavEntryDecorator

private object OhosSplitModePageComplexityDelegate : SplitModePageComplexityDelegate {
    @Composable
    override fun <T : Any> rememberNavEntryDecorator(): NavEntryDecorator<T> {
        return remember {
            NavEntryDecorator(
                onPop = { contentKey ->
                    SplitModePageComplexityRegistry.remove(splitModePageId(contentKey))
                }
            ) { entry ->
                val pageName = entry.pageName()
                val pageId = splitModePageId(entry.contentKey, pageName)
                Box(
                    modifier = Modifier.semantics {
                        splitModePageId = pageId
                        splitModePageName = pageName
                    }
                ) {
                    ObserveOhosSplitModePageComplexity(pageId = pageId)
                    entry.Content()
                }
            }
        }
    }
}

internal fun registerOhosSplitModePageComplexityDelegate() {
    SplitModePageComplexityDelegates.delegate = OhosSplitModePageComplexityDelegate
}

@Composable
private fun ObserveOhosSplitModePageComplexity(pageId: String) {
    val semanticsOwner = LocalSemanticsOwner.current
    LaunchedEffect(pageId) {
        if (semanticsOwner == null) {
            return@LaunchedEffect
        }

        val allNodes = semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)

        val pageRootNode = allNodes.firstOrNull { node ->
            node.config.getOrNull(SplitModePageIdKey) == pageId
        }

        if (pageRootNode == null) {
            return@LaunchedEffect
        }

        val complexity = pageRootNode.calculateComplexity()
        SplitModePageComplexityRegistry.update(
            pageId = pageId,
            complexity = complexity
        )
    }
}

private fun SemanticsNode.calculateComplexity(): PageSemanticsComplexity {
    var nodeCount = 0
    var maxDepth = 0

    fun dfs(node: SemanticsNode, depth: Int) {
        nodeCount += 1
        if (depth > maxDepth) {
            maxDepth = depth
        }
        node.children.forEach { child -> dfs(child, depth + 1) }
    }

    dfs(this, depth = 1)
    return PageSemanticsComplexity(nodeCount = nodeCount, depth = maxDepth)
}

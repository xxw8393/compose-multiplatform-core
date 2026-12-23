/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.interop

import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.napi.asString
import androidx.compose.ui.platform.SelfRenderBackendHooks

/**
 * Opportunistic bookkeeping for Compose controllers created **inside** an [ArkUIView] hole
 * (stressTest / nestedScrollOuterScroll pattern).
 *
 * Bind when the hole is composed and [JsObject] carries `id` (or [tag] fallback). Release on
 * hole [VIEW_REMOVED]/[onRelease] and again from parent [disposeAnything] (idempotent).
 *
 * Not a public child-registry product API — only auto-wiring on paths the framework already owns.
 */
internal object InteropEmbeddedComposeRegistry {
    private data class HoleKey(val parentId: String, val holeKey: String)

    /** parentId → (holeKey → childControllerId) */
    private val byParent: MutableMap<String, MutableMap<String, String>> = mutableMapOf()
    private var pendingHoleParentId: String? = null
    private var pendingHoleKey: String? = null

    fun resolveChildId(parameter: JsObject, tag: String?): String? {
        val fromParam = parameter["id"].asString()?.takeIf { it.isNotEmpty() }
        val fromTag = tag?.takeIf { it.isNotEmpty() }
        return fromParam ?: fromTag
    }

    fun bind(parentId: String, holeKey: String, childId: String) {
        if (parentId.isEmpty() || holeKey.isEmpty() || childId.isEmpty()) return
        if (childId == parentId) return
        val holes = byParent.getOrPut(parentId) { mutableMapOf() }
        val prev = holes.put(holeKey, childId)
        if (prev != null && prev != childId) {
            kLog.d(
                "InteropEmbeddedCompose bind overwrite parent=$parentId hole=$holeKey " +
                    "prev=$prev -> $childId"
            )
        } else {
            kLog.d("InteropEmbeddedCompose bind parent=$parentId hole=$holeKey child=$childId")
        }
    }

    fun bindIfPresent(parentId: String, holeKey: String, parameter: JsObject, tag: String?) {
        val childId = resolveChildId(parameter, tag)
        if (childId != null) {
            bind(parentId, holeKey, childId)
        } else if (parentId.isNotEmpty() && holeKey.isNotEmpty()) {
            pendingHoleParentId = parentId
            pendingHoleKey = holeKey
        }
    }

    fun clearPendingHole(parentId: String, holeKey: String) {
        if (pendingHoleParentId == parentId && pendingHoleKey == holeKey) {
            pendingHoleParentId = null
            pendingHoleKey = null
        }
    }

    fun claimPendingHoleIfEmbedded(childId: String) {
        val pId = pendingHoleParentId ?: return
        val hKey = pendingHoleKey ?: return
        pendingHoleParentId = null
        pendingHoleKey = null
        if (childId != pId) {
            bind(pId, hKey, childId)
        }
    }

    /**
     * Hole teardown path: drop binding and [BasicArkUIViewController.aboutToDisappear] the child
     * if it is still registered.
     */
    fun releaseHole(parentId: String, holeKey: String) {
        if (parentId.isEmpty() || holeKey.isEmpty()) return
        val childId = byParent[parentId]?.remove(holeKey) ?: return
        if (byParent[parentId].isNullOrEmpty()) {
            byParent.remove(parentId)
        }
        releaseController(childId, reason = "hole:$holeKey")
    }

    /**
     * Parent [disposeAnything] sweep: tear down every still-bound child under [parentId].
     */
    fun releaseChildrenOf(parentId: String) {
        if (parentId.isEmpty()) return
        val holes = byParent.remove(parentId) ?: return
        if (holes.isEmpty()) return
        kLog.d(
            "InteropEmbeddedCompose releaseChildrenOf parent=$parentId count=${holes.size} " +
                "children=${holes.values.joinToString()}"
        )
        // Snapshot values: aboutToDisappear may re-enter disposeAnything on the child.
        holes.values.toList().distinct().forEach { childId ->
            releaseController(childId, reason = "parent:$parentId")
        }
    }

    private fun releaseController(childId: String, reason: String) {
        val controller = BasicArkUIViewController.getController(childId)
        if (controller == null) {
            kLog.d("InteropEmbeddedCompose release skip (not in registry) child=$childId reason=$reason")
            return
        }
        kLog.d(
            "InteropEmbeddedCompose release aboutToDisappear child=$childId " +
                "registryId=${controller.id} reason=$reason"
        )
        controller.aboutToDisappear()
        // aboutToDisappear deliberately does not unregister (a plain router-back page may come
        // back), so the interop-hole destruction path must close the registry itself. Otherwise
        // controllerMap and the Skia sessions only ever grow, and the multi-instance hide gate
        // (active peers) stays latched forever -> heavy hide/deepGpu reclaim never runs.
        // Light-weight only: no disposeAnything / EGL / GL / DirectContext work here (runs on Main).
        // Idempotent: unregisterController() drops the entry only while it still maps to this
        // instance, and a repeated release for the same hole already returned at getController==null.
        controller.unregisterController()
        SelfRenderBackendHooks.disposeControllerSession?.invoke(controller.id)
    }
}

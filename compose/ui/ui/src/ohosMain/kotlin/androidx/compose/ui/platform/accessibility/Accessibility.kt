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

package androidx.compose.ui.platform.accessibility

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.unit.IntRect
import kotlinx.cinterop.Arena
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.arkui.ArkUI_AccessibilityEventType
import platform.arkui.ArkUI_Accessibility_ActionType
import platform.arkui.ArkUI_AccessibleAction
import platform.arkui.ArkUI_AccessibleGridInfo
import platform.arkui.ArkUI_AccessibleGridItemInfo
import platform.arkui.ArkUI_AccessibleRangeInfo
import platform.arkui.ArkUI_AccessibleRect
import platform.arkui.OH_ArkUI_AddAndGetAccessibilityElementInfo
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetAccessibilityDescription
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetAccessibilityFocused
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetAccessibilityGroup
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetAccessibilityLevel
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetAccessibilityOffset
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetAccessibilityOpacity
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetAccessibilityText
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetBackgroundColor
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetBackgroundImage
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetBlur
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetCheckable
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetChecked
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetChildNodeIds
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetClickable
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetComponentType
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetContents
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetCurrentItemIndex
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetEditable
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetElementId
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetEnabled
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetEndItemIndex
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetFocusable
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetFocused
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetGridInfo
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetGridItemInfo
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetHintText
import platform.arkui.ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetHitTestBehavior
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetIsHint
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetIsPassword
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetItemCount
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetLongClickable
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetOperationActions
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetParentId
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetRangeInfo
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetScreenRect
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetScrollable
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetSelected
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetSelectedTextEnd
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetSelectedTextStart
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetStartItemIndex
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetVisible
import platform.arkui.OH_ArkUI_AccessibilityElementInfoSetZIndex
import platform.arkui.OH_ArkUI_AccessibilityEventSetElementInfo
import platform.arkui.OH_ArkUI_AccessibilityEventSetEventType
import platform.arkui.OH_ArkUI_AccessibilityEventSetRequestFocusId
import platform.arkui.OH_ArkUI_AccessibilityEventSetTextAnnouncedForAccessibility
import platform.arkui.OH_ArkUI_SendAccessibilityAsyncEvent
import platform.arkui.OH_ArkUI_CreateAccessibilityElementInfo
import platform.arkui.OH_ArkUI_CreateAccessibilityEventInfo
import platform.arkui.OH_ArkUI_DestoryAccessibilityElementInfo
import platform.arkui.OH_ArkUI_DestoryAccessibilityEventInfo
import platform.arkui.OH_ArkUI_FindAccessibilityActionArgumentByKey

internal var accessibilityActiveQueryArena = Arena()

private val accessibilityQueryDepthLock = platformLockObject()
private var accessibilityQueryDepth = 0

// Keep the last N query Arenas: only clear the oldest round when the pool overflows, stretching
// ArkUI's async read window from "next round" to "N rounds later" so back-to-back queries do not
// reclaim a previous round's pointers while the background still reads them.
private const val ACCESSIBILITY_QUERY_ARENA_POOL_SIZE = 8
private val accessibilityQueryArenaPool = ArrayList<Arena>(ACCESSIBILITY_QUERY_ARENA_POOL_SIZE)

private fun resetAccessibilityActiveQueryArenaLocked() {
    accessibilityQueryArenaPool.add(accessibilityActiveQueryArena)
    if (accessibilityQueryArenaPool.size > ACCESSIBILITY_QUERY_ARENA_POOL_SIZE) {
        accessibilityQueryArenaPool.removeAt(0).clear()
    }
    accessibilityActiveQueryArena = Arena()
}

/**
 * Top-level accessibility native query scope: resets the Arena only when a new top-level query
 * enters (reclaiming the previous round); nested re-entry does not reset. Do not clear on callback
 * return: ArkUI reads pointers allocated this round asynchronously after [withMainThread] returns.
 */
internal inline fun <T> withAccessibilityQueryArena(block: () -> T): T {
    synchronized(accessibilityQueryDepthLock) {
        if (accessibilityQueryDepth++ == 0) {
            resetAccessibilityActiveQueryArenaLocked()
        }
    }
    try {
        return block()
    } finally {
        synchronized(accessibilityQueryDepthLock) {
            accessibilityQueryDepth--
        }
    }
}


typealias OHNativeXComponent = CPointer<cnames.structs.OH_NativeXComponent>?
typealias ArkUIAccessibilityProvider = CPointer<cnames.structs.ArkUI_AccessibilityProvider>?
typealias ArkUIAccessibilityElementInfo = CPointer<cnames.structs.ArkUI_AccessibilityElementInfo>?
typealias ArkUIAccessibilityEventInfo = CPointer<cnames.structs.ArkUI_AccessibilityEventInfo>?
typealias ArkUIAccessibilityActionArguments = CPointer<cnames.structs.ArkUI_AccessibilityActionArguments>?
typealias ArkUIAccessibilityElementInfoList = CPointer<cnames.structs.ArkUI_AccessibilityElementInfoList>?

private const val COMPOSE_A11Y_LOG_SEND_ASYNC_EVENT_CALLBACK = true

private fun checkA11yNativeResult(api: String, code: Int): Boolean {
    if (code == ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL) return true
    kLog.w("ComposeA11y:", "$api failed code=$code")
    return false
}

private inline fun invokeElementInfoSet(
    elementInfo: ArkUIAccessibilityElementInfo,
    api: String,
    crossinline block: (ArkUIAccessibilityElementInfo) -> Int,
): Boolean {
    if (elementInfo == null) {
        kLog.w("ComposeA11y:", "$api skipped: null elementInfo")
        return false
    }
    return checkA11yNativeResult(api, block(elementInfo))
}

private inline fun invokeEventInfoSet(
    eventInfo: ArkUIAccessibilityEventInfo,
    api: String,
    crossinline block: (ArkUIAccessibilityEventInfo) -> Int,
): Boolean {
    if (eventInfo == null) {
        kLog.w("ComposeA11y:", "$api skipped: null eventInfo")
        return false
    }
    return checkA11yNativeResult(api, block(eventInfo))
}

/**
 * [OH_ArkUI_SendAccessibilityAsyncEvent] completion; must be on top so that [staticCFunction] Illegal references are not caught.
 * Some OHOS versions fail delivery when callback is null; align with 0abbe66 successful version.
 */
private fun composeA11yOnSendAccessibilityAsyncEventCompleted(errorCode: Int) {
    if (errorCode != 0) {
        kLog.w("ComposeA11y:", "OH_ArkUI_SendAccessibilityAsyncEvent callback errorCode=$errorCode")
        return
    }
    if (!COMPOSE_A11Y_LOG_SEND_ASYNC_EVENT_CALLBACK) return
    // kLog.d("ComposeA11y:", "OH_ArkUI_SendAccessibilityAsyncEvent callback errorCode=$errorCode")
}

private val composeA11ySendAccessibilityAsyncEventCallback = staticCFunction<Int, Unit> { errorCode ->
    composeA11yOnSendAccessibilityAsyncEventCompleted(errorCode)
}

fun ArkUIAccessibilityElementInfo(): ArkUIAccessibilityElementInfo? {
    val p = OH_ArkUI_CreateAccessibilityElementInfo()
    if (p == null) {
        kLog.e("ComposeA11y:", "OH_ArkUI_CreateAccessibilityElementInfo returned null (OOM?)")
    }
    return p
}

fun ArkUIAccessibilityEventInfo(): ArkUIAccessibilityEventInfo? {
    val p = OH_ArkUI_CreateAccessibilityEventInfo()
    if (p == null) {
        kLog.e("ComposeA11y:", "OH_ArkUI_CreateAccessibilityEventInfo returned null (OOM?)")
    }
    return p
}

fun ArkUIAccessibilityEventInfo.setElementInfo(info: ArkUIAccessibilityElementInfo): Boolean =
    invokeEventInfoSet(this, "OH_ArkUI_AccessibilityEventSetElementInfo") { e ->
        OH_ArkUI_AccessibilityEventSetElementInfo(e, info)
    }

fun ArkUIAccessibilityEventInfo.setEventType(type: ArkUI_AccessibilityEventType): Boolean =
    invokeEventInfoSet(this, "OH_ArkUI_AccessibilityEventSetEventType") { e ->
        OH_ArkUI_AccessibilityEventSetEventType(e, type)
    }

fun ArkUIAccessibilityEventInfo.setRequestFocusId(id: Int): Boolean =
    invokeEventInfoSet(this, "OH_ArkUI_AccessibilityEventSetRequestFocusId") { e ->
        OH_ArkUI_AccessibilityEventSetRequestFocusId(e, id)
    }

fun ArkUIAccessibilityEventInfo.setTextAnnouncedForAccessibility(text: String?): Boolean =
    if (text == null) {
        true
    } else {
        invokeEventInfoSet(this, "OH_ArkUI_AccessibilityEventSetTextAnnouncedForAccessibility") { e ->
            OH_ArkUI_AccessibilityEventSetTextAnnouncedForAccessibility(e, text)
        }
    }

/**
 * Sends async event; destroys element/event after [OH_ArkUI_SendAccessibilityAsyncEvent] per NDK (`ndk-accessibility-xcomponent.md`).
 * [OH_ArkUI_SendAccessibilityAsyncEvent] is void; delivery result is reported only via [composeA11ySendAccessibilityAsyncEventCallback].
 *
 * @return false if [ArkUIAccessibilityProvider] is null (nothing queued to the system).
 */
fun ArkUIAccessibilityProvider.sendEvent(
    eventInfo: ArkUIAccessibilityEventInfo,
    elementInfo: ArkUIAccessibilityElementInfo,
): Boolean {
    if (eventInfo == null) {
        kLog.w("ComposeA11y:", "sendEvent skipped: null eventInfo")
        OH_ArkUI_DestoryAccessibilityElementInfo(elementInfo)
        return false
    }
    if (elementInfo == null) {
        kLog.w("ComposeA11y:", "sendEvent skipped: null elementInfo")
        OH_ArkUI_DestoryAccessibilityEventInfo(eventInfo)
        return false
    }
    val sent = if (this != null) {
        OH_ArkUI_SendAccessibilityAsyncEvent(this, eventInfo, composeA11ySendAccessibilityAsyncEventCallback)
        true
    } else {
        kLog.w("ComposeA11y:", "sendEvent: null provider, event not sent to system")
        false
    }
    OH_ArkUI_DestoryAccessibilityElementInfo(elementInfo)
    OH_ArkUI_DestoryAccessibilityEventInfo(eventInfo)
    return sent
}

/** NDK: [OH_ArkUI_DestoryAccessibilityEventInfo] (void). */
internal fun destroyAccessibilityEventInfo(info: ArkUIAccessibilityEventInfo?) {
    OH_ArkUI_DestoryAccessibilityEventInfo(info)
}

/** NDK: [OH_ArkUI_DestoryAccessibilityElementInfo] (void). */
internal fun destroyAccessibilityElementInfo(info: ArkUIAccessibilityElementInfo?) {
    OH_ArkUI_DestoryAccessibilityElementInfo(info)
}

operator fun ArkUIAccessibilityActionArguments.get(key: String): String? =
    memScoped {
        if (this@get == null) return@memScoped null
        val value = alloc<CPointerVar<ByteVar>>()
        val code = OH_ArkUI_FindAccessibilityActionArgumentByKey(this@get, key, value.ptr)
        if (code != ARKUI_ACCESSIBILITY_NATIVE_RESULT_SUCCESSFUL) {
            kLog.w("ComposeA11y:", "OH_ArkUI_FindAccessibilityActionArgumentByKey failed code=$code key=$key")
            return@memScoped null
        }
        value.value?.toKString()
    }

fun ArkUIAccessibilityActionArguments.getText(): String? = get("action_arguments_text")

/**
 * [OH_ArkUI_AddAndGetAccessibilityElementInfo]; returns null on allocation failure.
 */
fun ArkUIAccessibilityElementInfoList.addAndGetAccessibilityElementInfo(): ArkUIAccessibilityElementInfo? {
    if (this == null) {
        kLog.w("ComposeA11y:", "OH_ArkUI_AddAndGetAccessibilityElementInfo skipped: null list")
        return null
    }
    val p = OH_ArkUI_AddAndGetAccessibilityElementInfo(this)
    if (p == null) {
        kLog.e("ComposeA11y:", "OH_ArkUI_AddAndGetAccessibilityElementInfo returned null (OOM?)")
    }
    return p
}

// ArkUIAccessibilityElementInfo — all OH_ArkUI_AccessibilityElementInfoSet* return int32_t; check via [invokeElementInfoSet].

fun ArkUIAccessibilityElementInfo.setAccessibilityText(text: String?): Boolean =
    if (text == null) {
        true
    } else {
        invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetAccessibilityText") { el ->
            OH_ArkUI_AccessibilityElementInfoSetAccessibilityText(el, text)
        }
    }

fun ArkUIAccessibilityElementInfo.setAccessibilityDescription(desc: String?): Boolean =
    if (desc == null) {
        true
    } else {
        invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetAccessibilityDescription") { el ->
            OH_ArkUI_AccessibilityElementInfoSetAccessibilityDescription(el, desc)
        }
    }

fun ArkUIAccessibilityElementInfo.setAccessibilityFocused(focused: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetAccessibilityFocused") { el ->
        OH_ArkUI_AccessibilityElementInfoSetAccessibilityFocused(el, focused)
    }

fun ArkUIAccessibilityElementInfo.setAccessibilityOffset(offset: Int): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetAccessibilityOffset") { el ->
        OH_ArkUI_AccessibilityElementInfoSetAccessibilityOffset(el, offset)
    }

fun ArkUIAccessibilityElementInfo.setAccessibilityLevel(level: String?): Boolean =
    if (level == null) {
        true
    } else {
        invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetAccessibilityLevel") { el ->
            OH_ArkUI_AccessibilityElementInfoSetAccessibilityLevel(el, level)
        }
    }

fun ArkUIAccessibilityElementInfo.setAccessibilityGroup(group: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetAccessibilityGroup") { el ->
        OH_ArkUI_AccessibilityElementInfoSetAccessibilityGroup(el, group)
    }

fun ArkUIAccessibilityElementInfo.setAccessibilityOpacity(opacity: Float): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetAccessibilityOpacity") { el ->
        OH_ArkUI_AccessibilityElementInfoSetAccessibilityOpacity(el, opacity)
    }

fun ArkUIAccessibilityElementInfo.setBlur(blur: String?): Boolean =
    if (blur == null) {
        true
    } else {
        invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetBlur") { el ->
            OH_ArkUI_AccessibilityElementInfoSetBlur(el, blur)
        }
    }

fun ArkUIAccessibilityElementInfo.setBackgroundColor(color: String?): Boolean =
    if (color == null) {
        true
    } else {
        invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetBackgroundColor") { el ->
            OH_ArkUI_AccessibilityElementInfoSetBackgroundColor(el, color)
        }
    }

fun ArkUIAccessibilityElementInfo.setBackgroundImage(image: String?): Boolean =
    if (image == null) {
        true
    } else {
        invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetBackgroundImage") { el ->
            OH_ArkUI_AccessibilityElementInfoSetBackgroundImage(el, image)
        }
    }

fun ArkUIAccessibilityElementInfo.setChecked(checked: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetChecked") { el ->
        OH_ArkUI_AccessibilityElementInfoSetChecked(el, checked)
    }

fun ArkUIAccessibilityElementInfo.setCheckable(checkable: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetCheckable") { el ->
        OH_ArkUI_AccessibilityElementInfoSetCheckable(el, checkable)
    }

fun ArkUIAccessibilityElementInfo.setClickable(clickable: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetClickable") { el ->
        OH_ArkUI_AccessibilityElementInfoSetClickable(el, clickable)
    }

fun ArkUIAccessibilityElementInfo.setContents(contents: String?): Boolean =
    if (contents == null) {
        true
    } else {
        invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetContents") { el ->
            OH_ArkUI_AccessibilityElementInfoSetContents(el, contents)
        }
    }

fun ArkUIAccessibilityElementInfo.setComponentType(type: String?): Boolean =
    if (type == null) {
        true
    } else {
        invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetComponentType") { el ->
            OH_ArkUI_AccessibilityElementInfoSetComponentType(el, type)
        }
    }

fun ArkUIAccessibilityElementInfo.setCurrentItemIndex(index: Int): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetCurrentItemIndex") { el ->
        OH_ArkUI_AccessibilityElementInfoSetCurrentItemIndex(el, index)
    }

fun ArkUIAccessibilityElementInfo.setChildNodeIds(childCount: Int, ids: LongArray): Boolean {
    if (childCount == 0) {
        return true
    }
    if (childCount != ids.size) {
        kLog.w(
            "ComposeA11y:",
            "OH_ArkUI_AccessibilityElementInfoSetChildNodeIds skipped: childCount=$childCount size=${ids.size}",
        )
        return false
    }
    val arena = accessibilityActiveQueryArena
    val childNodeIds = arena.allocArray<LongVar>(childCount) { index ->
        value = ids[index]
    }
    return invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetChildNodeIds") { el ->
        OH_ArkUI_AccessibilityElementInfoSetChildNodeIds(el, childCount, childNodeIds)
    }
}

fun ArkUIAccessibilityElementInfo.setEnabled(enabled: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetEnabled") { el ->
        OH_ArkUI_AccessibilityElementInfoSetEnabled(el, enabled)
    }

fun ArkUIAccessibilityElementInfo.setEditable(editable: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetEditable") { el ->
        OH_ArkUI_AccessibilityElementInfoSetEditable(el, editable)
    }

fun ArkUIAccessibilityElementInfo.setElementId(id: Int): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetElementId") { el ->
        OH_ArkUI_AccessibilityElementInfoSetElementId(el, id)
    }

fun ArkUIAccessibilityElementInfo.setEndItemIndex(index: Int): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetEndItemIndex") { el ->
        OH_ArkUI_AccessibilityElementInfoSetEndItemIndex(el, index)
    }

fun ArkUIAccessibilityElementInfo.setFocused(focused: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetFocused") { el ->
        OH_ArkUI_AccessibilityElementInfoSetFocused(el, focused)
    }

fun ArkUIAccessibilityElementInfo.setFocusable(focusable: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetFocusable") { el ->
        OH_ArkUI_AccessibilityElementInfoSetFocusable(el, focusable)
    }

fun ArkUIAccessibilityElementInfo.setGridInfo(rowCount: Int, columnCount: Int, selectionMode: Int): Boolean {
    val arena = accessibilityActiveQueryArena
    val gridInfo = arena.alloc<ArkUI_AccessibleGridInfo> {
        this.rowCount = rowCount
        this.columnCount = columnCount
        this.selectionMode = selectionMode
    }
    return invokeElementInfoSet(this@setGridInfo, "OH_ArkUI_AccessibilityElementInfoSetGridInfo") { el ->
        OH_ArkUI_AccessibilityElementInfoSetGridInfo(el, gridInfo.ptr)
    }
}

fun ArkUIAccessibilityElementInfo.setGridItemInfo(
    heading: Boolean,
    selected: Boolean,
    columnIndex: Int,
    rowIndex: Int,
    columnSpan: Int,
    rowSpan: Int,
): Boolean {
    val arena = accessibilityActiveQueryArena
    val gridItemInfo = arena.alloc<ArkUI_AccessibleGridItemInfo> {
        this.columnIndex = columnIndex
        this.columnSpan = columnSpan
        this.heading = heading
        this.rowIndex = rowIndex
        this.rowSpan = rowSpan
        this.selected = selected
    }
    return invokeElementInfoSet(this@setGridItemInfo, "OH_ArkUI_AccessibilityElementInfoSetGridItemInfo") { el ->
        OH_ArkUI_AccessibilityElementInfoSetGridItemInfo(el, gridItemInfo.ptr)
    }
}

fun ArkUIAccessibilityElementInfo.setHintText(hint: String?): Boolean =
    if (hint == null) {
        true
    } else {
        invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetHintText") { el ->
            OH_ArkUI_AccessibilityElementInfoSetHintText(el, hint)
        }
    }

fun ArkUIAccessibilityElementInfo.setHitTestBehavior(behavior: String?): Boolean =
    if (behavior == null) {
        true
    } else {
        invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetHitTestBehavior") { el ->
            OH_ArkUI_AccessibilityElementInfoSetHitTestBehavior(el, behavior)
        }
    }

fun ArkUIAccessibilityElementInfo.setIsHint(isHint: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetIsHint") { el ->
        OH_ArkUI_AccessibilityElementInfoSetIsHint(el, isHint)
    }

fun ArkUIAccessibilityElementInfo.setIsPassword(isPassword: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetIsPassword") { el ->
        OH_ArkUI_AccessibilityElementInfoSetIsPassword(el, isPassword)
    }

fun ArkUIAccessibilityElementInfo.setItemCount(count: Int): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetItemCount") { el ->
        OH_ArkUI_AccessibilityElementInfoSetItemCount(el, count)
    }

fun ArkUIAccessibilityElementInfo.setLongClickable(longClickable: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetLongClickable") { el ->
        OH_ArkUI_AccessibilityElementInfoSetLongClickable(el, longClickable)
    }

fun ArkUIAccessibilityElementInfo.setOperationActions(
    actions: List<Pair<ArkUI_Accessibility_ActionType, String?>>
): Boolean {
    if (actions.isEmpty()) {
        return true
    }
    val arena = accessibilityActiveQueryArena
    val descPtrs = actions.map { (_, desc) ->
        desc.orEmpty().cstr.getPointer(arena)
    }
    val operationActions = arena.allocArray<ArkUI_AccessibleAction>(actions.size) { index ->
        actionType = actions[index].first
        description = descPtrs[index]
    }
    return invokeElementInfoSet(this@setOperationActions, "OH_ArkUI_AccessibilityElementInfoSetOperationActions") { el ->
        OH_ArkUI_AccessibilityElementInfoSetOperationActions(el, actions.size, operationActions)
    }
}

fun ArkUIAccessibilityElementInfo.setParentId(id: Int): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetParentId") { el ->
        OH_ArkUI_AccessibilityElementInfoSetParentId(el, id)
    }

fun ArkUIAccessibilityElementInfo.setRangeInfo(min: Double, max: Double, current: Double): Boolean {
    val arena = accessibilityActiveQueryArena
    val rangeInfo = arena.alloc<ArkUI_AccessibleRangeInfo> {
        this.current = current
        this.min = min
        this.max = max
    }
    return invokeElementInfoSet(this@setRangeInfo, "OH_ArkUI_AccessibilityElementInfoSetRangeInfo") { el ->
        OH_ArkUI_AccessibilityElementInfoSetRangeInfo(el, rangeInfo.ptr)
    }
}

fun ArkUIAccessibilityElementInfo.setSelected(selected: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetSelected") { el ->
        OH_ArkUI_AccessibilityElementInfoSetSelected(el, selected)
    }

fun ArkUIAccessibilityElementInfo.setScrollable(scrollable: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetScrollable") { el ->
        OH_ArkUI_AccessibilityElementInfoSetScrollable(el, scrollable)
    }

fun ArkUIAccessibilityElementInfo.setSelectedTextEnd(end: Int): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetSelectedTextEnd") { el ->
        OH_ArkUI_AccessibilityElementInfoSetSelectedTextEnd(el, end)
    }

fun ArkUIAccessibilityElementInfo.setSelectedTextStart(start: Int): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetSelectedTextStart") { el ->
        OH_ArkUI_AccessibilityElementInfoSetSelectedTextStart(el, start)
    }

fun ArkUIAccessibilityElementInfo.setStartItemIndex(index: Int): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetStartItemIndex") { el ->
        OH_ArkUI_AccessibilityElementInfoSetStartItemIndex(el, index)
    }

fun ArkUIAccessibilityElementInfo.setScreenRect(rect: IntRect): Boolean {
    val arena = accessibilityActiveQueryArena
    val cRect = arena.alloc<ArkUI_AccessibleRect> {
        leftTopX = rect.left
        leftTopY = rect.top
        rightBottomX = rect.right
        rightBottomY = rect.bottom
    }
    return invokeElementInfoSet(this@setScreenRect, "OH_ArkUI_AccessibilityElementInfoSetScreenRect") { el ->
        OH_ArkUI_AccessibilityElementInfoSetScreenRect(el, cRect.ptr)
    }
}

fun ArkUIAccessibilityElementInfo.setVisible(visible: Boolean): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetVisible") { el ->
        OH_ArkUI_AccessibilityElementInfoSetVisible(el, visible)
    }

fun ArkUIAccessibilityElementInfo.setZIndex(index: Int): Boolean =
    invokeElementInfoSet(this, "OH_ArkUI_AccessibilityElementInfoSetZIndex") { el ->
        OH_ArkUI_AccessibilityElementInfoSetZIndex(el, index)
    }

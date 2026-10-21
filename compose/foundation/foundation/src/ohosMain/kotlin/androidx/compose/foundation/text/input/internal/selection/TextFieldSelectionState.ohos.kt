/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.foundation.text.input.internal.selection

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapAndPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.internal.hasText
import androidx.compose.foundation.text.Handle
import androidx.compose.foundation.text.TextDragObserver
import androidx.compose.foundation.text.input.TextFieldCharSequence
import androidx.compose.foundation.text.input.internal.fromDecorationToTextLayout
import androidx.compose.foundation.text.input.internal.selection.TextFieldSelectionState.InputType
import androidx.compose.foundation.text.input.internal.selection.TextToolbarState.Cursor
import androidx.compose.foundation.text.input.internal.selection.TextToolbarState.None
import androidx.compose.foundation.text.input.internal.selection.TextToolbarState.Selection
import androidx.compose.foundation.text.selection.ClicksCounter
import androidx.compose.foundation.text.selection.MouseSelectionObserver
import androidx.compose.foundation.text.selection.SelectionAdjustment
import androidx.compose.foundation.text.selection.mouseSelection
import androidx.compose.foundation.text.selection.touchSelectionFirstPress
import androidx.compose.foundation.text.selection.isMouseOrTouchPad
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.util.fastAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * TODO: switch long press mode
 * When false: long-press + drag moves cursor (iOS-style).
 * When true: long-press starts word selection, drag extends selection (Android-style).
 */
var ohosLongPressStartsSelection: Boolean = true

/** Runs platform-specific text tap gestures logic (iOS-style: tap + press with toolbar state). */
internal actual suspend fun TextFieldSelectionState.detectTextFieldTapGestures(
    pointerInputScope: PointerInputScope,
    interactionSource: MutableInteractionSource?,
    requestFocus: () -> Unit,
    showKeyboard: () -> Unit
) {
    val selectionState = this
    pointerInputScope.detectTapAndPress(
        onTap = { offset ->
            requestFocus()

            if (selectionState.enabled && selectionState.isWindowAndTextFieldFocused) {
                if (!selectionState.readOnly) {
                    showKeyboard()
                    if (selectionState.textFieldState.visualText.isNotEmpty()) {
                        selectionState.showCursorHandle = true
                    }
                }

                val coercedOffset =
                    selectionState.textLayoutState.coercedInVisibleBoundsOfInputText(offset)
                selectionState.placeCursorAtNearestOffset(
                    selectionState.textLayoutState.fromDecorationToTextLayout(coercedOffset)
                )

                // OHOS: do not auto-show the cursor toolbar (Paste etc.) on tap.
                selectionState.updateTextToolbarState(None)
            }
        },
        onPress = { offset ->
            interactionSource?.let { interactionSource ->
                coroutineScope {
                    launch {
                        selectionState.pressInteraction?.let { oldValue ->
                            val interaction = PressInteraction.Cancel(oldValue)
                            interactionSource.emit(interaction)
                            selectionState.pressInteraction = null
                        }

                        val press = PressInteraction.Press(offset)
                        interactionSource.emit(press)
                        selectionState.pressInteraction = press
                    }
                    val success = tryAwaitRelease()
                    selectionState.pressInteraction?.let { pressInteraction ->
                        val endInteraction =
                            if (success) {
                                PressInteraction.Release(pressInteraction)
                            } else {
                                PressInteraction.Cancel(pressInteraction)
                            }
                        interactionSource.emit(endInteraction)
                    }
                    selectionState.pressInteraction = null
                }
            }
        }
    )
}

/** Runs platform-specific text selection gestures logic (iOS-style: 1=long-press drag, 2=word, 3+=paragraph). */
internal actual suspend fun TextFieldSelectionState.textFieldSelectionGestures(
    pointerInputScope: PointerInputScope,
    mouseSelectionObserver: MouseSelectionObserver,
    textDragObserver: TextDragObserver
) {
    val selectionState = this
    val ohosTextDragObserver = OhosTextFieldTextDragObserver(selectionState)
    val clicksCounter = ClicksCounter(pointerInputScope.viewConfiguration)
    pointerInputScope.awaitEachGesture {
        while (true) {
            val downEvent = awaitDown()
            clicksCounter.update(downEvent.changes[0])
            val isPrecise = downEvent.isMouseOrTouchPad()
            if (
                isPrecise &&
                downEvent.buttons.isPrimaryPressed &&
                downEvent.changes.fastAll { !it.isConsumed }
            ) {
                mouseSelection(mouseSelectionObserver, clicksCounter, downEvent)
            } else if (!isPrecise) {
                when (clicksCounter.clicks) {
                    1 -> {
                        touchSelectionFirstPress(
                            observer = ohosTextDragObserver,
                            downEvent = downEvent
                        )
                    }

                    2 -> {
                        doRepeatingTapSelection(
                            downEvent.changes.first(),
                            selectionState,
                            SelectionAdjustment.Word
                        )
                    }

                    else -> {
                        val downChange = downEvent.changes.first()
                        clearSelection(downChange, selectionState)
                        doRepeatingTapSelection(
                            downChange,
                            selectionState,
                            SelectionAdjustment.Paragraph
                        )
                    }
                }
            }
        }
    }
}

private fun doRepeatingTapSelection(
    touchChange: PointerInputChange,
    selectionState: TextFieldSelectionState,
    selectionAdjustment: SelectionAdjustment
) {
    val selectionOffset = selectionState.textLayoutState.getOffsetForPosition(
        position = touchChange.position
    )
    touchChange.consume()

    val newSelection = selectionState.updateSelection(
        selectionState.textFieldState.visualText,
        selectionOffset,
        selectionOffset,
        isStartHandle = false,
        adjustment = selectionAdjustment,
        hapticFeedbackType = HapticFeedbackType.TextHandleMove,
    )

    selectionState.textFieldState.selectCharsIn(newSelection)
    selectionState.updateTextToolbarState(Selection)
}

private fun clearSelection(
    touchChange: PointerInputChange,
    selectionState: TextFieldSelectionState
) {
    val selectionOffset = selectionState.textLayoutState.getOffsetForPosition(
        position = touchChange.position
    )
    val clearedSelection = selectionState.updateSelection(
        TextFieldCharSequence(selectionState.textFieldState.visualText, TextRange.Zero),
        selectionOffset,
        selectionOffset,
        isStartHandle = false,
        adjustment = SelectionAdjustment.None,
        hapticFeedbackType = HapticFeedbackType.TextHandleMove,
    )
    selectionState.textFieldState.selectCharsIn(clearedSelection)
}

private class OhosTextFieldTextDragObserver(
    private val textFieldSelectionState: TextFieldSelectionState,
    private val requestFocus: () -> Unit = {}
) : TextDragObserver {
    private var dragBeginPosition: Offset = Offset.Unspecified
    private var dragTotalDistance: Offset = Offset.Zero
    // Used when ohosLongPressStartsSelection == true (Android-style long-press select)
    private var dragBeginOffsetInText: Int = -1
    private var actingHandle: Handle = Handle.SelectionEnd
    private var selectionAdjustmentMode: SelectionAdjustment = SelectionAdjustment.Word

    private fun onDragStop() {
        if (dragBeginPosition.isSpecified) {
            textFieldSelectionState.clearHandleDragging()
            dragBeginPosition = Offset.Unspecified
            dragTotalDistance = Offset.Zero
            dragBeginOffsetInText = -1
            selectionAdjustmentMode = SelectionAdjustment.Word
            textFieldSelectionState.directDragGestureInitiator = InputType.None
            requestFocus()
            textFieldSelectionState.clearHandleDragging()
        }
    }

    override fun onDown(point: Offset) = Unit

    override fun onUp() = Unit

    override fun onStop() = onDragStop()

    override fun onCancel() = onDragStop()

    override fun onStart(startPoint: Offset, selectionAdjustment: SelectionAdjustment) {
        if (!textFieldSelectionState.enabled) return

        textFieldSelectionState.directDragGestureInitiator = InputType.Touch
        dragBeginPosition = startPoint
        dragTotalDistance = Offset.Zero
        selectionAdjustmentMode = selectionAdjustment

        if (ohosLongPressStartsSelection) {
            // Android-style: long-press starts word selection, drag extends
            dragBeginOffsetInText = -1
            textFieldSelectionState.showCursorHandle = false
            textFieldSelectionState.updateHandleDragging(handle = actingHandle, position = startPoint)

            if (textFieldSelectionState.textLayoutState.layoutResult == null) return

            val visualText = textFieldSelectionState.textFieldState.visualText
            val offset = textFieldSelectionState.textLayoutState.getOffsetForPosition(startPoint)
            val isAtTextEnd = offset >= visualText.length

            if (
                visualText.isEmpty() ||
                isAtTextEnd ||
                !textFieldSelectionState.textLayoutState.isPositionOnText(startPoint)
            ) {
                textFieldSelectionState.hapticFeedBack?.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                textFieldSelectionState.textFieldState.placeCursorBeforeCharAt(offset)
                textFieldSelectionState.showCursorHandle = visualText.isNotEmpty()
                textFieldSelectionState.updateTextToolbarState(Cursor)
            } else {
                val newSelection = textFieldSelectionState.updateSelection(
                    textFieldCharSequence = TextFieldCharSequence(
                        textFieldSelectionState.textFieldState.visualText,
                        TextRange.Zero
                    ),
                    startOffset = offset,
                    endOffset = offset,
                    isStartHandle = false,
                    adjustment = selectionAdjustmentMode,
                    hapticFeedbackType = HapticFeedbackType.TextHandleMove,
                )
                textFieldSelectionState.textFieldState.selectCharsIn(newSelection)
                textFieldSelectionState.updateTextToolbarState(Selection)
                dragBeginOffsetInText = newSelection.start
            }
        } else {
            // iOS-style: long-press + drag moves cursor only
            textFieldSelectionState.hapticFeedBack?.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            if (!textFieldSelectionState.textLayoutState.isPositionOnText(startPoint)) {
                val offset = textFieldSelectionState.textLayoutState.getOffsetForPosition(startPoint)
                textFieldSelectionState.textFieldState.placeCursorBeforeCharAt(offset)
            } else {
                if (textFieldSelectionState.textFieldState.visualText.isEmpty()) return
                val coercedOffset =
                    textFieldSelectionState.textLayoutState.coercedInVisibleBoundsOfInputText(startPoint)
                textFieldSelectionState.placeCursorAtNearestOffset(
                    textFieldSelectionState.textLayoutState.fromDecorationToTextLayout(coercedOffset)
                )
            }
            textFieldSelectionState.showCursorHandle = true
            textFieldSelectionState.updateHandleDragging(Handle.Cursor, startPoint)
        }
    }

    override fun onDrag(delta: Offset) {
        if (!textFieldSelectionState.enabled) return

        dragTotalDistance += delta
        val currentDragPosition = dragBeginPosition + dragTotalDistance

        if (ohosLongPressStartsSelection) {
            // Android-style: extend selection
            val layoutResult = textFieldSelectionState.textLayoutState.layoutResult
            if (layoutResult == null || textFieldSelectionState.textFieldState.visualText.isEmpty()) return

            val startOffset: Int
            val endOffset: Int
            val adjustment: SelectionAdjustment

            if (
                dragBeginOffsetInText < 0 &&
                !textFieldSelectionState.textLayoutState.isPositionOnText(currentDragPosition)
            ) {
                startOffset = textFieldSelectionState.textLayoutState.getOffsetForPosition(dragBeginPosition)
                endOffset = textFieldSelectionState.textLayoutState.getOffsetForPosition(currentDragPosition)
                adjustment = if (startOffset == endOffset) SelectionAdjustment.None else selectionAdjustmentMode
            } else {
                val textLength = layoutResult.layoutInput.text.length
                startOffset = dragBeginOffsetInText.takeIf { it in 0..textLength }
                    ?: textFieldSelectionState.textLayoutState.getOffsetForPosition(
                        position = dragBeginPosition,
                        coerceInVisibleBounds = false,
                    )
                endOffset = textFieldSelectionState.textLayoutState.getOffsetForPosition(
                    position = currentDragPosition,
                    coerceInVisibleBounds = false,
                )
                if (dragBeginOffsetInText < 0 && startOffset == endOffset) return
                adjustment = selectionAdjustmentMode
                textFieldSelectionState.updateTextToolbarState(Selection)
            }

            val prevSelection = textFieldSelectionState.textFieldState.visualText.selection
            var newSelection = textFieldSelectionState.updateSelection(
                textFieldCharSequence = textFieldSelectionState.textFieldState.visualText,
                startOffset = startOffset,
                endOffset = endOffset,
                isStartHandle = false,
                adjustment = adjustment,
                allowPreviousSelectionCollapsed = false,
                hapticFeedbackType = HapticFeedbackType.TextHandleMove,
            )
            if (dragBeginOffsetInText == -1 && !newSelection.collapsed) {
                dragBeginOffsetInText = newSelection.start
            }
            if (newSelection.reversed) {
                newSelection = TextRange(newSelection.end, newSelection.start)
            }
            if (newSelection != prevSelection) {
                actingHandle = when {
                    newSelection.start != prevSelection.start && newSelection.end == prevSelection.end ->
                        Handle.SelectionStart
                    newSelection.start == prevSelection.start && newSelection.end != prevSelection.end ->
                        Handle.SelectionEnd
                    else -> {
                        val newMiddle = (newSelection.start + newSelection.end) / 2f
                        val prevMiddle = (prevSelection.start + prevSelection.end) / 2f
                        if (newMiddle > prevMiddle) Handle.SelectionEnd else Handle.SelectionStart
                    }
                }
            }
            if (prevSelection.collapsed || !newSelection.collapsed) {
                textFieldSelectionState.textFieldState.selectCharsIn(newSelection)
            }
            textFieldSelectionState.updateHandleDragging(handle = actingHandle, position = currentDragPosition)
        } else {
            // iOS-style: move cursor only
            if (textFieldSelectionState.textFieldState.visualText.isEmpty()) return
            val coercedOffset =
                textFieldSelectionState.textLayoutState.coercedInVisibleBoundsOfInputText(currentDragPosition)
            textFieldSelectionState.placeCursorAtNearestOffset(
                textFieldSelectionState.textLayoutState.fromDecorationToTextLayout(coercedOffset)
            )
            textFieldSelectionState.updateHandleDragging(Handle.Cursor, currentDragPosition)
        }
    }
}

private suspend fun AwaitPointerEventScope.awaitDown(): PointerEvent {
    var event: PointerEvent
    do {
        event = awaitPointerEvent(PointerEventPass.Main)
    } while (!event.changes.fastAll { it.changedToDownIgnoreConsumed() })
    return event
}

internal actual class ClipboardPasteState actual constructor(private val clipboard: Clipboard) {
    private var _hasClip: Boolean by mutableStateOf(false)
    private var _hasText: Boolean by mutableStateOf(false)

    actual val hasText: Boolean
        get() = _hasText

    actual val hasClip: Boolean
        get() = _hasClip

    actual suspend fun update() {
        val entry = clipboard.getClipEntry()
        _hasClip = entry != null
        _hasText = entry.hasText()
    }
}

// TODO: Implement context menu support for OHOS 
// ohos Implement : TextToolbar（textToolbarHandler → PlatformTextToolbar → ArkUI TextToolbar）
internal actual fun Modifier.addBasicTextFieldTextContextMenuComponents(
    state: TextFieldSelectionState,
    coroutineScope: CoroutineScope
): Modifier = this

/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.foundation.text.input.internal.selection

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
import androidx.compose.foundation.text.selection.MouseSelectionObserver
import androidx.compose.foundation.text.selection.SelectionAdjustment
import androidx.compose.foundation.text.selection.awaitSelectionGestures
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Runs platform-specific text tap gestures logic. */
internal actual suspend fun TextFieldSelectionState.detectTextFieldTapGestures(
    pointerInputScope: PointerInputScope,
    interactionSource: MutableInteractionSource?,
    requestFocus: () -> Unit,
    showKeyboard: () -> Unit
) {
    pointerInputScope.detectTapAndPress(
        onTap = { offset ->
            requestFocus()

            if (enabled && isWindowAndTextFieldFocused) {
                if (!readOnly) {
                    showKeyboard()
                    if (textFieldState.visualText.isNotEmpty()) {
                        showCursorHandle = true
                    }
                }

                val coercedOffset =
                    textLayoutState.coercedInVisibleBoundsOfInputText(offset)
                placeCursorAtNearestOffset(
                    textLayoutState.fromDecorationToTextLayout(coercedOffset)
                )

                updateTextToolbarState(None)
            }
        },
        onPress = { offset ->
            interactionSource?.let { interactionSource ->
                coroutineScope {
                    launch {
                        // Remove any old interactions if we didn't fire stop / cancel properly
                        pressInteraction?.let { oldValue ->
                            val interaction = PressInteraction.Cancel(oldValue)
                            interactionSource.emit(interaction)
                            pressInteraction = null
                        }

                        val press = PressInteraction.Press(offset)
                        interactionSource.emit(press)
                        pressInteraction = press
                    }
                    val success = tryAwaitRelease()
                    pressInteraction?.let { pressInteraction ->
                        val endInteraction =
                            if (success) {
                                PressInteraction.Release(pressInteraction)
                            } else {
                                PressInteraction.Cancel(pressInteraction)
                            }
                        interactionSource.emit(endInteraction)
                    }
                    pressInteraction = null
                }
            }
        }
    )
}

/** Runs platform-specific text selection gestures logic. */
internal actual suspend fun TextFieldSelectionState.textFieldSelectionGestures(
    pointerInputScope: PointerInputScope,
    mouseSelectionObserver: MouseSelectionObserver,
    textDragObserver: TextDragObserver
) {
    pointerInputScope.awaitSelectionGestures(
        mouseSelectionObserver = mouseSelectionObserver,
        textDragObserver = OhosTextFieldTextDragObserver(this),
    )
}

private class OhosTextFieldTextDragObserver(
    private val textFieldSelectionState: TextFieldSelectionState,
) : TextDragObserver {
    private var dragBeginOffsetInText = -1
    private var dragBeginPosition: Offset = Offset.Unspecified
    private var dragTotalDistance: Offset = Offset.Zero
    private var actingHandle: Handle = Handle.SelectionEnd
    private var selectionAdjustmentMode: SelectionAdjustment = SelectionAdjustment.Word

    private fun onDragStop() {
        if (dragBeginPosition.isSpecified) {
            textFieldSelectionState.clearHandleDragging()
            dragBeginOffsetInText = -1
            dragBeginPosition = Offset.Unspecified
            dragTotalDistance = Offset.Zero
            selectionAdjustmentMode = SelectionAdjustment.Word
            textFieldSelectionState.directDragGestureInitiator = InputType.None
        }
    }

    override fun onDown(point: Offset) = Unit

    override fun onUp() = Unit

    override fun onStop() = onDragStop()

    override fun onCancel() = onDragStop()

    override fun onStart(startPoint: Offset, selectionAdjustment: SelectionAdjustment) {
        if (!textFieldSelectionState.enabled) return

        textFieldSelectionState.directDragGestureInitiator = InputType.Touch
        textFieldSelectionState.showCursorHandle = false
        textFieldSelectionState.updateHandleDragging(actingHandle, startPoint)

        dragBeginOffsetInText = -1
        dragBeginPosition = startPoint
        dragTotalDistance = Offset.Zero
        selectionAdjustmentMode = selectionAdjustment

        if (textFieldSelectionState.textLayoutState.layoutResult == null) return

        val visualText = textFieldSelectionState.textFieldState.visualText
        val offset = textFieldSelectionState.textLayoutState.getOffsetForPosition(startPoint)
        val isAtTextEnd = offset >= visualText.length

        if (
            visualText.isEmpty() ||
                isAtTextEnd ||
                !textFieldSelectionState.textLayoutState.isPositionOnText(startPoint)
        ) {
            textFieldSelectionState.hapticFeedBack?.performHapticFeedback(
                HapticFeedbackType.TextHandleMove
            )
            textFieldSelectionState.textFieldState.placeCursorBeforeCharAt(offset)
            textFieldSelectionState.showCursorHandle = visualText.isNotEmpty()
            textFieldSelectionState.updateTextToolbarState(Cursor)
            return
        }

        val newSelection =
            textFieldSelectionState.updateSelection(
                textFieldCharSequence =
                    TextFieldCharSequence(
                        visualText,
                        TextRange.Zero,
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

    override fun onDrag(delta: Offset) {
        if (
            !textFieldSelectionState.enabled ||
                textFieldSelectionState.textLayoutState.layoutResult == null ||
                textFieldSelectionState.textFieldState.visualText.isEmpty()
        ) {
            return
        }

        dragTotalDistance += delta
        val currentDragPosition = dragBeginPosition + dragTotalDistance

        val startOffset: Int
        val endOffset: Int
        val adjustment: SelectionAdjustment

        if (
            dragBeginOffsetInText < 0 &&
                !textFieldSelectionState.textLayoutState.isPositionOnText(currentDragPosition)
        ) {
            startOffset =
                textFieldSelectionState.textLayoutState.getOffsetForPosition(dragBeginPosition)
            endOffset =
                textFieldSelectionState.textLayoutState.getOffsetForPosition(currentDragPosition)
            adjustment =
                if (startOffset == endOffset) {
                    SelectionAdjustment.None
                } else {
                    selectionAdjustmentMode
                }
        } else {
            startOffset =
                dragBeginOffsetInText.takeIf { it >= 0 }
                    ?: textFieldSelectionState.textLayoutState.getOffsetForPosition(
                        position = dragBeginPosition,
                        coerceInVisibleBounds = false,
                    )
            endOffset =
                textFieldSelectionState.textLayoutState.getOffsetForPosition(
                    position = currentDragPosition,
                    coerceInVisibleBounds = false,
                )
            if (dragBeginOffsetInText < 0 && startOffset == endOffset) return
            adjustment = selectionAdjustmentMode
            textFieldSelectionState.updateTextToolbarState(Selection)
        }

        val previousSelection = textFieldSelectionState.textFieldState.visualText.selection
        var newSelection =
            textFieldSelectionState.updateSelection(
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
        if (newSelection != previousSelection) {
            actingHandle =
                when {
                    newSelection.start != previousSelection.start &&
                        newSelection.end == previousSelection.end -> Handle.SelectionStart
                    newSelection.start == previousSelection.start &&
                        newSelection.end != previousSelection.end -> Handle.SelectionEnd
                    else -> {
                        val newMiddle = (newSelection.start + newSelection.end) / 2f
                        val previousMiddle =
                            (previousSelection.start + previousSelection.end) / 2f
                        if (newMiddle > previousMiddle) {
                            Handle.SelectionEnd
                        } else {
                            Handle.SelectionStart
                        }
                    }
                }
        }

        if (previousSelection.collapsed || !newSelection.collapsed) {
            textFieldSelectionState.textFieldState.selectCharsIn(newSelection)
        }
        textFieldSelectionState.updateHandleDragging(actingHandle, currentDragPosition)
    }
}

internal actual class ClipboardPasteState actual constructor(private val clipboard: Clipboard) {
    private var _hasClip by mutableStateOf(false)
    private var _hasText by mutableStateOf(false)

    actual val hasText: Boolean get() = _hasText
    actual val hasClip: Boolean get() = _hasClip

    actual suspend fun update() {
        val clipEntry = clipboard.getClipEntry()
        _hasClip = clipEntry != null
        _hasText = clipEntry.hasText()
    }
}

internal actual fun Modifier.addBasicTextFieldTextContextMenuComponents(
    state: TextFieldSelectionState,
    coroutineScope: CoroutineScope
): Modifier = this

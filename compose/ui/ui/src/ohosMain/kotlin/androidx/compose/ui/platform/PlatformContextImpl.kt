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

@file:OptIn(
    androidx.compose.runtime.ExperimentalComposeApi::class,
    androidx.compose.runtime.InternalComposeApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class
)
package androidx.compose.ui.platform

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.node.ImageDrawObserver
import androidx.compose.ui.node.ImageDrawObserverProvider
import androidx.compose.ui.platform.textinput.EnterKeyType
import androidx.compose.ui.platform.textinput.InputConnection
import androidx.compose.ui.platform.textinput.InputMethodManager
import androidx.compose.ui.platform.textinput.OhosTextConfig
import androidx.compose.ui.text.input.BackspaceCommand
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.EditCommand
import androidx.compose.ui.text.input.FinishComposingTextCommand
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PlatformTextInputService
import androidx.compose.ui.text.input.SetComposingRegionCommand
import androidx.compose.ui.text.input.SetComposingTextCommand
import androidx.compose.ui.text.input.SetSelectionCommand
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * PlatformContextImpl
 *
 * @author gavinbaoliu
 * @since 2024/5/14
 */
internal class PlatformContextImpl(
    private val windowContext: PlatformWindowContext,
    override val textInputService: PlatformTextInputService,
    override val textToolbar: TextToolbar,
    override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener?,
    densityProvider: () -> Density,
    override val dragAndDropManager: PlatformDragAndDropManager,
    val accessibilityManager: AccessibilityManager,
    override val architectureComponentsOwner: PlatformArchitectureComponentsOwner,
    override val windowInsets: PlatformWindowInsets = EmptyPlatformWindowInsets,
    /** Retained for source compatibility; the cache is global in Compose 1.12. */
    private val offscreenLayerSnapshotCacheEnabled: Boolean = false,
    override val prefetchScheduler: PlatformPrefetchScheduler,
    private val sendImeKeyEvent: (KeyEvent) -> Unit,
    private val imageController: InternalArkUIViewController,
) : PlatformContext by PlatformContext.Empty(),
    ImageDrawObserverProvider {
    override fun createImageDrawObserver(): ImageDrawObserver? = imageDrawObserverFactory?.invoke(imageController)

    override val windowInfo: WindowInfo
        get() = windowContext.windowInfo

    override fun convertLocalToWindowPosition(localPosition: Offset): Offset {
        val containerPosition = windowContext.positionInWindow
        return if (containerPosition.isSpecified) localPosition + containerPosition
        else Offset.Unspecified
    }

    override fun convertWindowToLocalPosition(positionInWindow: Offset): Offset {
        val containerPosition = windowContext.positionInWindow
        return if (containerPosition.isSpecified) positionInWindow - containerPosition
        else Offset.Unspecified
    }

    override fun convertLocalToScreenPosition(localPosition: Offset): Offset {
        val containerPosition = windowContext.positionOnScreen
        return if (containerPosition.isSpecified) localPosition + containerPosition
        else Offset.Unspecified
    }

    override fun convertScreenToLocalPosition(positionOnScreen: Offset): Offset {
        val containerPosition = windowContext.positionOnScreen
        return if (containerPosition.isSpecified) positionOnScreen - containerPosition
        else Offset.Unspecified
    }

    override val viewConfiguration = object : ViewConfiguration by super.viewConfiguration {

        override val maximumFlingVelocity: Float
            get() = with(densityProvider()) { MAXIMUM_FLING_VELOCITY.toPx() }
    }

    override suspend fun startInputMethod(request: PlatformTextInputMethodRequest): Nothing {
        // This is the "new" text input session API in CMP 1.9.x (PlatformTextInputModifierNode).
        // On OHOS we bridge it to inputMethod.getController().attach(...) and translate events back
        // to Compose via request.onEditCommand / request.onImeAction.

        val initialValue = runCatching { request.value() }.getOrElse { TextFieldValue() }
        val textConfig = OhosTextConfig(request.imeOptions, initialValue)
        val editGeneration = mutableIntStateOf(0)

        fun applyImeCommands(commands: List<EditCommand>) {
            request.onEditCommand(commands)
            // Read back the editor state after input transformations, including rejected edits.
            val newValue = request.value()
            textConfig.value = newValue
            InputMethodManager.notifySelectionChange(textConfig)
            // Recheck even when a legacy field rejects the edit and restores the previous value.
            editGeneration.intValue++
        }

        val inputConnection = object : InputConnection {
            override fun insertText(text: String) {
                applyImeCommands(listOf(CommitTextCommand(text, 1)))
            }

            override fun deleteBackward(length: Int) {
                if (length <= 0) return
                applyImeCommands(List(length) { BackspaceCommand() })
            }

            override fun setPreviewText(text: String, rangeStart: Int, rangeEnd: Int) {
                if (rangeStart != rangeEnd) {
                    applyImeCommands(
                        listOf(
                            SetComposingRegionCommand(rangeStart, rangeEnd),
                            SetComposingTextCommand(text, 1),
                        )
                    )
                } else {
                    applyImeCommands(listOf(SetComposingTextCommand(text, 1)))
                }
            }

            override fun finishTextPreview() {
                applyImeCommands(listOf(FinishComposingTextCommand()))
            }

            override fun sendKeyEvent(event: KeyEvent) {
                sendImeKeyEvent(event)
            }

            override fun selectRange(start: Int, end: Int) {
                applyImeCommands(listOf(SetSelectionCommand(start, end)))
            }

            override fun performEditorAction(editorAction: Int): Boolean {
                if (editorAction == EnterKeyType.NEWLINE.value) {
                    // TODO(OHOS-IME): Consolidate newline submission into a single path.
                    // Some IMEs may send both insertText("\n") and performEditorAction(NEWLINE)
                    // for one Enter press, which can cause duplicate newlines.
                    applyImeCommands(listOf(CommitTextCommand("\n", 1)))
                    return true
                }
                // Best-effort mapping: OHOS sends EnterKeyType values.
                val imeAction = when (editorAction) {
                    EnterKeyType.UNSPECIFIED.value -> ImeAction.Default
                    EnterKeyType.GO.value -> ImeAction.Go
                    EnterKeyType.SEARCH.value -> ImeAction.Search
                    EnterKeyType.SEND.value -> ImeAction.Send
                    EnterKeyType.NEXT.value -> ImeAction.Next
                    EnterKeyType.DONE.value -> ImeAction.Done
                    EnterKeyType.PREVIOUS.value -> ImeAction.Previous
                    else -> ImeAction.Default
                }
                request.onImeAction?.invoke(imeAction)
                return true
            }
        }

        var token: Long? = null
        try {
            InputMethodManager.prepareInput(textInputService, textConfig, inputConnection)
            token = InputMethodManager.showCurrentKeyboard(textInputService, allowReconnect = true)
            kLog.e("CMP_IME_DIAG PlatformContextImpl startInputMethod token=$token")

            coroutineScope {
                launch {
                    snapshotFlow { editGeneration.intValue to request.value() }
                        .collect { (_, value) ->
                            val selectionChanged =
                                textConfig.value.text != value.text ||
                                    textConfig.value.selection != value.selection
                            textConfig.value = value
                            if (selectionChanged) {
                                InputMethodManager.notifySelectionChange(textConfig)
                            }
                        }
                }
                awaitCancellation()
            }
        } finally {
            InputMethodManager.endInput(textConfig)
            kLog.e("CMP_IME_DIAG PlatformContextImpl finishInputMethod token=$token")
        }
    }

    companion object {
        var imageDrawObserverFactory: ((InternalArkUIViewController) -> ImageDrawObserver)? = null

        // android.view.ViewConfiguration#MAXIMUM_FLING_VELOCITY = 8000dp.
        // Refer to iOS flying experience, low initial speed, low friction fling
        private val MAXIMUM_FLING_VELOCITY = 5000.dp
    }
}

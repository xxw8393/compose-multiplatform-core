/*
 * Copyright 2026 Eazytec Co., Ltd.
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
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class,
)

package androidx.compose.ui.scene

import androidx.compose.runtime.ExperimentalComposeApi
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.arkui.TouchEvent
import androidx.compose.ui.currentTimeMillis
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputCoexistenceFlags
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.interop.OhosTrace
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * Routes ArkTS mouse / pinch / wheel events into [ComposeScene] pointer streams.
 * Shares [activeChangedPointers] with the mediator touch path so ids stay consistent.
 */
@OptIn(InternalComposeApi::class)
internal class OhosComposePointerInputRouter(
    private val scene: () -> ComposeScene,
    private val inputModeManager: InputModeManager,
    private val heldModifiers: OhosHeldPointerKeyboardModifiers,
    private val activeChangedPointers: MutableMap<PointerId, ComposeScenePointer>,
    private val suppressGc: (PointerEventType) -> Unit,
) {
    /** Bits 1,2,4,8,16 — primary..forward; updated from ArkTS [onMouse]. */
    var composeMouseButtonHeldBits: Int = 0
        private set

    /** Stable id for [onMouse] stream; avoids colliding with touch ids from Ark. */
    private val ohMousePointerId = PointerId(0x10_0000_0000L)

    /**
     * Last real [onMouse] position. Dual purpose: gates the unplug synthesis (null → no mouse
     * event ever arrived → no hover exists), and is the stale-state reference for zombie
     * detection while the mouse is gone.
     */
    private var lastMousePosition: Offset? = null

    /**
     * True after the mouse device was removed until the mouse is proven back. ArkUI re-dispatches
     * the last mouse state on window/layout changes (e.g. IME popup) even with no mouse attached,
     * which would resurrect hover. A re-dispatch repeats the exact pre-unplug state, so while
     * this is set, a Move at the exact last position is dropped as a zombie; any other mouse
     * event (moved position, press, release) can only come from a real mouse and re-opens the
     * gate — re-plug recovery thus does not depend on the ETS presence message ('1').
     */
    private var mouseDeviceGone = false

    /**
     * Parking position for the mouse-removed "cursor left the window" move: just outside the
     * root's top-left corner — the closest position to the window that still reports as
     * out-of-bounds, i.e. where a real cursor sits right after leaving through that corner.
     * Being outside the root bounds IS the signal (it is what re-types the Move to Exit), so
     * in-bounds coordinates such as (0,0) would fail twice: no Exit would be generated, and
     * the element under that point would gain hover. [Offset.Unspecified] would be dropped by
     * buildCache's valid-position check instead of dispatching.
     */
    private val mouseGonePosition = Offset(-1f, -1f)

    private data class OhosPinchSession(
        var center: Offset,
        var lastScale: Float,
    )

    private var pinchSession: OhosPinchSession? = null

    fun resetMouseButtonHeldBits() {
        composeMouseButtonHeldBits = 0
    }

    /** Mouse presence returned (re-plug); stop dropping [onMouse] events. */
    fun onMouseDeviceRestored() {
        mouseDeviceGone = false
    }

    /**
     * Mouse device hot-unplugged: the OS produces no pointer event for a disappearing cursor,
     * so hovered nodes would keep their hover state forever. Simulate "cursor left the window":
     * a Move with the mouse parked outside the root bounds reuses the upstream out-of-bounds
     * path (RootNodeOwner forces isInBounds=false for out-of-bounds positions; HitPathTracker
     * then re-types the Move to Exit for every node tracking the mouse) and resets hover state.
     *
     * The signal must ride in the position, not the event type: CanvasLayersComposeScene routes
     * events with pressed pointers to the gesture owner and rewrites their type to Move, so an
     * Exit-typed event with the riding touches below would arrive as a plain Move and never
     * clear hover (the with-touch unplug bug this replaces).
     */
    fun sendMouseRemoved() {
        // Coexistence off = original upstream behavior: skip the synthesis entirely (and the
        // zombie gate below, which is only meaningful paired with it). With upstream
        // isOutOfBounds semantics, the riding out-of-bounds mouse change would cancel
        // in-progress touch gestures, so a partial gate is not safe.
        if (!PointerInputCoexistenceFlags.isHoverTouchCoexistenceEnabled) return
        mouseDeviceGone = true
        // No mouse event ever seen → no hover was established → nothing to reset.
        if (lastMousePosition == null) return
        resetMouseButtonHeldBits()
        activeChangedPointers.remove(ohMousePointerId)
        val mousePtr = ComposeScenePointer(
            id = ohMousePointerId,
            position = mouseGonePosition,
            pressed = false,
            type = PointerType.Mouse,
            pressure = 1f,
            historical = emptyList(),
        )
        // Ride along any pressed touches so the pressed-pointer set stays continuous across
        // this event; otherwise SyntheticEventSender would synthesize a touch Release for them
        // while the fingers are still down. Touch-only nodes never see the mouse change
        // (relevant-changes filtering) and the never-pressed Mouse exemption in
        // isOutOfBounds keeps it from cancelling in-progress touch gestures.
        val pointers = activeChangedPointers.values.toList() + mousePtr
        OhosTrace.traceSync("sendComposeMouseRemovedEvent") {
            scene().sendPointerEvent(
                eventType = PointerEventType.Move,
                pointers = pointers,
                buttons = aggregateScenePointerButtons(pointers),
                keyboardModifiers = heldModifiers.merge(PointerKeyboardModifiers()),
                scrollDelta = Offset.Zero,
                timeMillis = currentTimeMillis(),
                nativeEvent = null,
                button = null,
            )
        }
    }

    fun aggregateScenePointerButtons(pointers: List<ComposeScenePointer>): PointerButtons {
        val bits = composeMouseButtonHeldBits
        var touchLikePrimary = false
        for (p in pointers) {
            if (!p.pressed) continue
            if (p.id != ohMousePointerId &&
                (p.type == PointerType.Touch || p.type == PointerType.Stylus)
            ) {
                touchLikePrimary = true
            }
        }
        return PointerButtons(
            isPrimaryPressed = ((bits and 1) != 0) || touchLikePrimary,
            isSecondaryPressed = (bits and 2) != 0,
            isTertiaryPressed = (bits and 4) != 0,
            isBackPressed = (bits and 8) != 0,
            isForwardPressed = (bits and 16) != 0,
        )
    }

    /**
     * Dispatches wheel/axis scroll when the native JSON carries non-zero scroll delta.
     * @return `true` if consumed, `false` if dropped, `null` if not a scroll event.
     */
    fun dispatchScrollIfPresent(
        event: napi_value,
        density: Float,
        getChangedPointers: (napi_value, Float) -> List<ComposeScenePointer>,
        eventTimestampMillis: (napi_value) -> Long,
    ): Boolean? {
        val fromEvent = OhosNapiMultiDeviceInputReader.readKeyboardModifiers(event)
        val merged = heldModifiers.merge(fromEvent)
        // Shift-for-scroll: trust axis only. Sticky shiftHeld (IME Shift toggle misses KeyUp)
        // must not remap vertical wheel to horizontal. Ctrl/Alt still use held for zoom etc.
        val keyboardModifiers = PointerKeyboardModifiers(
            isCtrlPressed = merged.isCtrlPressed,
            isMetaPressed = merged.isMetaPressed,
            isAltPressed = merged.isAltPressed,
            isShiftPressed = fromEvent.isShiftPressed,
        )
        val scrollDelta =
            OhosNapiMultiDeviceInputReader.readScrollDeltaPixels(event, density, keyboardModifiers)
        if (scrollDelta == Offset.Zero) {
            return null
        }
        suppressGc(PointerEventType.Move)
        val changed = getChangedPointers(event, density)
        val pos = changed.firstOrNull()?.position
            ?: OhosNapiMultiDeviceInputReader.readFallbackPositionPixels(event, density)
        if (pos == null) {
            kLog.w("ComposeSceneMediator", "scroll event dropped: no position")
            return false
        }
        inputModeManager.requestInputMode(InputMode.Touch)
        val scrollPointers = listOf(
            ComposeScenePointer(
                id = PointerId(0),
                position = pos,
                pressed = false,
                type = PointerType.Mouse,
                pressure = 1f,
                historical = emptyList(),
            ),
        )
        return OhosTrace.traceSync("sendPointerScrollEvent") {
            scene().sendPointerEvent(
                eventType = PointerEventType.Scroll,
                pointers = scrollPointers,
                buttons = PointerButtons(),
                keyboardModifiers = keyboardModifiers,
                scrollDelta = scrollDelta,
                timeMillis = eventTimestampMillis(event),
                nativeEvent = TouchEvent(event),
                button = null,
            )
        }.anyChangeConsumed
    }

    /**
     * ArkTS [onMouse] → Compose pointer stream with correct [PointerButtons] / [PointerButton].
     */
    fun sendMousePointerEvent(event: napi_value, density: Float): Boolean {
        val action = OhosNapiMultiDeviceInputReader.readOptionalInt32(event, "action") ?: 3
        val eventType = when (action) {
            1 -> PointerEventType.Press
            2 -> PointerEventType.Release
            3 -> PointerEventType.Move
            else -> PointerEventType.Move
        }
        val buttonBitRaw = OhosNapiMultiDeviceInputReader.readOptionalInt32(event, "buttonBit") ?: 0
        val buttonBit = buttonBitRaw.takeLowestOneBit()
        when (eventType) {
            PointerEventType.Press -> {
                if (buttonBit != 0) composeMouseButtonHeldBits = composeMouseButtonHeldBits or buttonBit
            }
            PointerEventType.Release -> {
                if (buttonBit != 0) composeMouseButtonHeldBits = composeMouseButtonHeldBits and buttonBit.inv()
            }
            else -> {}
        }
        val x = OhosNapiMultiDeviceInputReader.readOptionalDouble(event, "x")
            ?: OhosNapiMultiDeviceInputReader.readOptionalDouble(event, "windowX")
        val y = OhosNapiMultiDeviceInputReader.readOptionalDouble(event, "y")
            ?: OhosNapiMultiDeviceInputReader.readOptionalDouble(event, "windowY")
        if (x == null || y == null) {
            return false
        }
        if (pinchSession != null &&
            eventType == PointerEventType.Move &&
            composeMouseButtonHeldBits == 0
        ) {
            return false
        }
        val timeMillis = OhosNapiMultiDeviceInputReader.readMouseEventTimeMillis(event)
        val pos = Offset((x * density).toFloat(), (y * density).toFloat())

        if (mouseDeviceGone) {
            // Zombie re-dispatch: an exact repeat of the pre-unplug hover state. Anything else
            // (a moved position, a press or release) can only come from a real mouse.
            val stale = lastMousePosition
            if (stale != null && eventType == PointerEventType.Move && pos == stale) {
                return false
            }
            mouseDeviceGone = false
        }
        lastMousePosition = pos

        suppressGc(eventType)
        val changedButton = if (buttonBit != 0 &&
            (eventType == PointerEventType.Press || eventType == PointerEventType.Release)
        ) {
            OhosNapiMultiDeviceInputReader.composeBitToPointerButton(buttonBit)
        } else {
            null
        }
        val mousePtr = ComposeScenePointer(
            id = ohMousePointerId,
            position = pos,
            pressed = composeMouseButtonHeldBits != 0,
            type = PointerType.Mouse,
            pressure = 1f,
            historical = emptyList(),
        )
        activeChangedPointers.removeIf { (_, pointer) -> !pointer.pressed }
        activeChangedPointers[ohMousePointerId] = mousePtr
        val pointers = activeChangedPointers.values.toList()
        return OhosTrace.traceSync("sendComposeMousePointerEvent") {
            scene().sendPointerEvent(
                eventType = eventType,
                pointers = pointers,
                buttons = aggregateScenePointerButtons(pointers),
                keyboardModifiers = heldModifiers.merge(
                    OhosNapiMultiDeviceInputReader.readKeyboardModifiers(event)
                ),
                scrollDelta = Offset.Zero,
                timeMillis = timeMillis,
                nativeEvent = null,
                button = changedButton,
            )
        }.anyChangeConsumed
    }

    /** ArkTS [onAxisEvent] trackpad pinch to Compose 1.12 native scale events. */
    fun sendPinchPointerEvent(event: napi_value, density: Float): Boolean {
        val phase = OhosNapiMultiDeviceInputReader.readOptionalInt32(event, "phase") ?: 1
        val scale = (OhosNapiMultiDeviceInputReader.readOptionalDouble(event, "scale") ?: 1.0)
            .toFloat()
            .coerceIn(0.05f, 20f)
        val x = OhosNapiMultiDeviceInputReader.readOptionalDouble(event, "x")
            ?: OhosNapiMultiDeviceInputReader.readOptionalDouble(event, "windowX")
        val y = OhosNapiMultiDeviceInputReader.readOptionalDouble(event, "y")
            ?: OhosNapiMultiDeviceInputReader.readOptionalDouble(event, "windowY")
        if (x == null || y == null) {
            kLog.w("ComposeSceneMediator", "pinch event dropped: missing x/y")
            return false
        }
        val center = Offset((x * density).toFloat(), (y * density).toFloat())
        val timeMillis = OhosNapiMultiDeviceInputReader.readMouseEventTimeMillis(event)
        val eventType = when (phase) {
            0 -> PointerEventType.ScaleStart
            2 -> PointerEventType.ScaleEnd
            else -> PointerEventType.ScaleChange
        }
        if (eventType == PointerEventType.ScaleStart) {
            inputModeManager.requestInputMode(InputMode.Touch)
            pinchSession = OhosPinchSession(center = center, lastScale = scale)
        }
        val session = pinchSession
        if (session == null && eventType != PointerEventType.ScaleEnd) {
            kLog.w("ComposeSceneMediator", "pinch event dropped: no active session")
            return false
        }
        val scaleGestureFactor =
            if (eventType == PointerEventType.ScaleChange && session != null) {
                (scale / session.lastScale.coerceAtLeast(0.0001f)).also {
                    session.lastScale = scale
                    session.center = center
                }
            } else {
                1f
        }
        suppressGc(eventType)
        val result = OhosTrace.traceSync("sendComposePinchPointerEvent") {
            scene().sendPointerEvent(
                eventType = eventType,
                position = center,
                timeMillis = timeMillis,
                type = PointerType.Mouse,
                keyboardModifiers = heldModifiers.merge(PointerKeyboardModifiers()),
                nativeEvent = null,
                scaleGestureFactor = scaleGestureFactor,
            )
        }
        if (eventType == PointerEventType.ScaleEnd) {
            pinchSession = null
        }
        return result.anyChangeConsumed
    }

    /**
     * Shift+F10 / Menu → synthetic secondary click at [position] for [ContextMenuArea] handling.
     */
    fun dispatchSyntheticSecondaryClick(position: Offset) {
        val secondaryButtonBit = 2
        var timeMillis = currentTimeMillis()
        dispatchOhMousePointerAt(
            eventType = PointerEventType.Move,
            position = position,
            timeMillis = timeMillis,
            changedButtonBit = 0,
        )
        timeMillis += 1
        dispatchOhMousePointerAt(
            eventType = PointerEventType.Press,
            position = position,
            timeMillis = timeMillis,
            changedButtonBit = secondaryButtonBit,
        )
        timeMillis += 1
        dispatchOhMousePointerAt(
            eventType = PointerEventType.Release,
            position = position,
            timeMillis = timeMillis,
            changedButtonBit = secondaryButtonBit,
        )
    }

    private fun dispatchOhMousePointerAt(
        eventType: PointerEventType,
        position: Offset,
        timeMillis: Long,
        changedButtonBit: Int,
    ): PointerEventResult {
        when (eventType) {
            PointerEventType.Press -> {
                if (changedButtonBit != 0) {
                    composeMouseButtonHeldBits = composeMouseButtonHeldBits or changedButtonBit
                }
            }
            PointerEventType.Release -> {
                if (changedButtonBit != 0) {
                    composeMouseButtonHeldBits = composeMouseButtonHeldBits and changedButtonBit.inv()
                }
            }
            else -> {}
        }
        suppressGc(eventType)
        val mousePtr = ComposeScenePointer(
            id = ohMousePointerId,
            position = position,
            pressed = composeMouseButtonHeldBits != 0,
            type = PointerType.Mouse,
            pressure = 1f,
            historical = emptyList(),
        )
        activeChangedPointers.removeIf { (_, pointer) -> !pointer.pressed }
        activeChangedPointers[ohMousePointerId] = mousePtr
        val pointers = activeChangedPointers.values.toList()
        val changedButton =
            if (changedButtonBit != 0 &&
                (eventType == PointerEventType.Press || eventType == PointerEventType.Release)
            ) {
                OhosNapiMultiDeviceInputReader.composeBitToPointerButton(changedButtonBit)
            } else {
                null
            }
        return scene().sendPointerEvent(
            eventType = eventType,
            pointers = pointers,
            buttons = aggregateScenePointerButtons(pointers),
            keyboardModifiers = heldModifiers.merge(PointerKeyboardModifiers()),
            scrollDelta = Offset.Zero,
            timeMillis = timeMillis,
            nativeEvent = null,
            button = changedButton,
        )
    }

    private fun <K, V> MutableMap<K, V>.removeIf(predicate: (Map.Entry<K, V>) -> Boolean) {
        val iterator = iterator()
        while (iterator.hasNext()) {
            if (predicate(iterator.next())) {
                iterator.remove()
            }
        }
    }
}

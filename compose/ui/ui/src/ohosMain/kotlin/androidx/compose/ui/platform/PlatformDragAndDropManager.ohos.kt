package androidx.compose.ui.platform

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.arkui.messenger.onReceive
import androidx.compose.ui.arkui.messenger.send
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.scene.ComposeSceneDragAndDropNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

/**
 * Platform Drag and Drop Manager for HarmonyOS.
 *
 * This implementation delegates drag-start to ArkTS `DragAndDropProxy` via Messenger,
 * and consumes drag/drop events sent back from ArkTS.
 */
@InternalComposeUiApi
internal class HarmonyOSDragAndDropManager(
    private val viewController: InternalArkUIViewController,
    private val getComposeRootDragAndDropNode: () -> ComposeSceneDragAndDropNode
) : PlatformDragAndDropManager {

    private val rootNode: ComposeSceneDragAndDropNode
        get() = getComposeRootDragAndDropNode()

    private var dragActionIdCounter: Int = 0
    private var activeDragActionId: Int? = null
    private var currentDropSessionAccepted: Boolean = false

    override val isRequestDragAndDropTransferRequired: Boolean
        get() = true

    init {
        registerDragAndDropEventReceiver()
    }

    override fun requestDragAndDropTransfer(
        source: PlatformDragAndDropSource,
        offset: Offset
    ) {
        var isTransferStarted = false
        val dragAndDropSourceScope = object : PlatformDragAndDropSource.StartTransferScope {
            override fun startDragAndDropTransfer(
                transferData: DragAndDropTransferData,
                decorationSize: Size,
                drawDragDecoration: DrawScope.() -> Unit
            ): Boolean {
                isTransferStarted = startDrag(transferData, decorationSize, drawDragDecoration, offset)
                return isTransferStarted
            }
        }

        with(source) {
            dragAndDropSourceScope.startDragAndDropTransfer(offset) {
                isTransferStarted
            }
        }
    }

    private fun startDrag(
        transferData: DragAndDropTransferData,
        decorationSize: Size,
        drawDragDecoration: DrawScope.() -> Unit,
        touchPoint: Offset
    ): Boolean {
        return try {
            if (activeDragActionId != null) {
                cancelActiveDrag()
            }

            val width = decorationSize.width.roundToInt().coerceAtLeast(0)
            val height = decorationSize.height.roundToInt().coerceAtLeast(0)
            val previewTouchPointX = touchPoint.x.coerceIn(0f, decorationSize.width)
            val previewTouchPointY = touchPoint.y.coerceIn(0f, decorationSize.height)

            if (!previewTouchPointX.isFinite() || !previewTouchPointY.isFinite()) {
                kLog.d("HarmonyOSDragAndDropManager: Invalid touch point, x=$previewTouchPointX, y=$previewTouchPointY")
                return false
            }

            val dragId = ++dragActionIdCounter

            val previewImageBase64 = createDragPreviewImage(
                decorationSize = decorationSize,
                drawDragDecoration = drawDragDecoration
            )

            val requestJson = buildStartDragRequestJson(
                dragId = dragId,
                transferData = transferData,
                previewWidth = width,
                previewHeight = height,
                previewTouchPointX = previewTouchPointX,
                previewTouchPointY = previewTouchPointY,
                previewImageBase64 = previewImageBase64
            )

            val response = viewController.messenger.send(MESSAGE_TYPE_START_DRAG, requestJson)
            if (response == null) {
                kLog.d("HarmonyOSDragAndDropManager: startDrag response is null")
                return false
            }

            val success = parseBooleanField(response, "success") ?: false
            if (!success) {
                val error = parseStringField(response, "error")
                kLog.d("HarmonyOSDragAndDropManager: startDrag failed, response=$response, error=$error")
                return false
            }

            activeDragActionId = parseIntField(response, "dragActionId") ?: dragId
            true
        } catch (e: Exception) {
            kLog.e("HarmonyOSDragAndDropManager: startDrag exception: ${e.message}")
            e.printStackTrace()
            false
        }
    }

    private fun registerDragAndDropEventReceiver() {
        viewController.messenger.onReceive(MESSAGE_TYPE_DROP_EVENT) { message ->
            handleDropEventMessage(message)
            ""
        }
        viewController.messenger.onReceive(MESSAGE_TYPE_DRAG_RESULT) { message ->
            handleDragResultMessage(message)
            ""
        }
    }

    private fun handleDropEventMessage(message: String) {
        val eventType = parseStringField(message, "type")
        if (eventType == null) {
            kLog.d("HarmonyOSDragAndDropManager: ERROR - failed to parse eventType from message, message length=${message.length}")
            return
        }

        val dragAndDropEvent = DragAndDropEvent(eventDataJson = message)

        // ArkTS path does not emit explicit DRAG_START. Accept the session lazily on first event.
        if (!currentDropSessionAccepted && eventType != EVENT_TYPE_END) {
            currentDropSessionAccepted = rootNode.acceptDragAndDropTransfer(dragAndDropEvent)
            if (!currentDropSessionAccepted) {
                return
            }
        }

        when (eventType) {
            EVENT_TYPE_ENTER -> {
                rootNode.onEntered(dragAndDropEvent)
            }
            EVENT_TYPE_MOVE -> {
                rootNode.onMoved(dragAndDropEvent)

                val hasEligibleDropTarget = rootNode.hasEligibleDropTarget
                val statusJson = "{\"hasEligibleDropTarget\":$hasEligibleDropTarget}"
                viewController.messenger.send(MESSAGE_TYPE_UPDATE_DROP_TARGET_STATUS, statusJson)
            }
            EVENT_TYPE_LEAVE -> {
                rootNode.onExited(dragAndDropEvent)
            }
            EVENT_TYPE_DROP -> {
                val result = rootNode.onDrop(dragAndDropEvent)
            }
            EVENT_TYPE_END -> {
                rootNode.onEnded(dragAndDropEvent)
                currentDropSessionAccepted = false
            }
            else -> {
                kLog.d("HarmonyOSDragAndDropManager: unknown eventType=$eventType, ignoring")
                // Ignore unknown event type.
            }
        }
    }

    private fun handleDragResultMessage(message: String) {
        val status = parseStringField(message, "status")
        if (status == null) {
            kLog.d("HarmonyOSDragAndDropManager: failed to parse status from drag result message")
            return
        }
        if (status == DRAG_STATUS_ENDED) {
            activeDragActionId = null
            currentDropSessionAccepted = false
        }
    }

    private fun cancelActiveDrag() {
        val dragActionId = activeDragActionId ?: return
        val cancelJson = "{\"dragActionId\":$dragActionId}"
        val result = viewController.messenger.send(MESSAGE_TYPE_CANCEL_DRAG, cancelJson)
        activeDragActionId = null
        currentDropSessionAccepted = false
    }

    fun dispose() {
        cancelActiveDrag()
    }

    private fun createDragPreviewImage(
        decorationSize: Size,
        drawDragDecoration: DrawScope.() -> Unit
    ): String? {
        return try {
            val width = decorationSize.width.roundToInt().coerceAtLeast(1)
            val height = decorationSize.height.roundToInt().coerceAtLeast(1)

            val imageBitmap = ImageBitmap(
                width = width,
                height = height,
                hasAlpha = true
            )

            val canvas = Canvas(imageBitmap)
            val canvasScope = CanvasDrawScope()
            val density = Density(density = viewController.density)

            canvasScope.draw(density, LayoutDirection.Ltr, canvas, decorationSize) {
                drawRect(
                    color = Color.Transparent,
                    topLeft = Offset.Zero,
                    size = decorationSize,
                    alpha = 1f,
                    style = Fill
                )
                drawDragDecoration()
            }

            // convert Skia Image to PNG
            val skiaBitmap = imageBitmap.asSkiaBitmap()
            val skiaImage = Image.makeFromBitmap(skiaBitmap)
            val encodedData = skiaImage.encodeToData(EncodedImageFormat.PNG)

            if (encodedData == null) {
                kLog.d("HarmonyOSDragAndDropManager: failed to encode preview image to PNG")
                return null
            }

            val base64 = encodedData.bytes.encodeBase64()
            base64
        } catch (e: Exception) {
            kLog.e("HarmonyOSDragAndDropManager: failed to create drag preview image: ${e.message}")
            e.printStackTrace()
            null
        }
    }

    private fun ByteArray.encodeBase64(): String {
        val base64Chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val result = StringBuilder((size * 4 / 3) + 4)
        var i = 0
        while (i < size) {
            val b1 = this[i++].toInt() and 0xFF
            val b2 = if (i < size) this[i++].toInt() and 0xFF else 0
            val b3 = if (i < size) this[i++].toInt() and 0xFF else 0

            val bitmap = (b1 shl 16) or (b2 shl 8) or b3

            result.append(base64Chars[(bitmap shr 18) and 63])
            result.append(base64Chars[(bitmap shr 12) and 63])
            result.append(if (i - 2 < size) base64Chars[(bitmap shr 6) and 63] else '=')
            result.append(if (i - 1 < size) base64Chars[bitmap and 63] else '=')
        }
        return result.toString()
    }

    private fun buildStartDragRequestJson(
        dragId: Int,
        transferData: DragAndDropTransferData,
        previewWidth: Int,
        previewHeight: Int,
        previewTouchPointX: Float,
        previewTouchPointY: Float,
        previewImageBase64: String?
    ): String {
        val text = transferData.text.orEmpty()
        val escapedText = escapeJson(text)

        return buildString {
            append("{")
            append("\"id\":").append(dragId).append(",")
            append("\"pointerId\":0,")
            append("\"data\":{")
            append("\"type\":\"text\",")
            append("\"content\":\"").append(escapedText).append("\",")
            append("\"mimeType\":\"text/plain\",")
            append("\"abstract\":\"\"")
            append("},")
            append("\"preview\":{")
            append("\"width\":").append(previewWidth).append(",")
            append("\"height\":").append(previewHeight).append(",")
            if (previewImageBase64 != null) {
                append("\"pixelMap\":\"").append(previewImageBase64).append("\",")
            }
            append("\"text\":\"").append(escapedText).append("\"")
            append("},")
            append("\"touchPoint\":{")
            append("\"x\":").append(previewTouchPointX).append(",")
            append("\"y\":").append(previewTouchPointY)
            append("}")
            append("}")
        }
    }

    private fun escapeJson(value: String): String = buildString(value.length + 8) {
        value.forEach { c ->
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
    }

    private fun parseStringField(json: String, field: String): String? {
        val regex = Regex("\"$field\"\\s*:\\s*\"([^\"]*)\"")
        val match = regex.find(json)
        if (match == null) {
            kLog.d("HarmonyOSDragAndDropManager: parseStringField failed for field='$field', json length=${json.length}, json preview=${json.take(200)}")
            return null
        }
        val result = match.groupValues.getOrNull(1)
        return result
    }

    private fun parseIntField(json: String, field: String): Int? {
        val regex = Regex("\"$field\"\\s*:\\s*(-?\\d+)")
        return regex.find(json)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun parseBooleanField(json: String, field: String): Boolean? {
        val regex = Regex("\"$field\"\\s*:\\s*(true|false)")
        return when (regex.find(json)?.groupValues?.getOrNull(1)) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private companion object {
        private const val MESSAGE_TYPE_START_DRAG = "compose.ui.DragAndDrop:startDrag"
        private const val MESSAGE_TYPE_CANCEL_DRAG = "compose.ui.DragAndDrop:cancelDrag"
        private const val MESSAGE_TYPE_DROP_EVENT = "compose.ui.DragAndDrop:dropEvent"
        private const val MESSAGE_TYPE_DRAG_RESULT = "compose.ui.DragAndDrop:dragResult"
        private const val MESSAGE_TYPE_UPDATE_DROP_TARGET_STATUS = "compose.ui.DragAndDrop:updateDropTargetStatus"

        private const val EVENT_TYPE_ENTER = "enter"
        private const val EVENT_TYPE_MOVE = "move"
        private const val EVENT_TYPE_LEAVE = "leave"
        private const val EVENT_TYPE_DROP = "drop"
        private const val EVENT_TYPE_END = "end"

        private const val DRAG_STATUS_ENDED = "ENDED"
    }
}

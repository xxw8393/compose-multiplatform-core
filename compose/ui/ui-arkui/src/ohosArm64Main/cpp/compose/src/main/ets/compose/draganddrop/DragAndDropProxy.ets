import { Messenger } from '../messenger/Messenger';
import { dragController, UIContext, curves } from '@kit.ArkUI';
import { unifiedDataChannel, uniformTypeDescriptor } from '@kit.ArkData';
import { image } from '@kit.ImageKit';
import { fileUri } from '@kit.CoreFileKit';
import ComposeLogger from '../logger/ComposeLogger';

const TAG = "DragAndDropProxy"

// Data configuration type definition
class DragDataConfig {
  type: string = ""
  content: string = ""
  mimeType?: string
  abstract?: string
}

class PreviewConfig {
  width: number = 0
  height: number = 0
  pixelMap?: string
  text?: string
}

class Position {
  x: number = 0
  y: number = 0
}

class DragData {
  type: string = ""
  content: string = ""
}

class DropEventData {
  type: string = ""
  position: Position = new Position()
  data: DragData | null = null
}

class DragResult {
  success: boolean = false
  error: string | null = null
  status?: string
  result?: string
  dragActionId?: number | null
}

class DragResultMessage {
  dragId: number = 0
  success: boolean = false
  error: string | null = null
  status?: string
  result?: string
  dragActionId?: number | null
}

class DragStatusResponse {
  status: string = ""
  result: string | null = null
}

class StartDragRequest {
  id: number = 0
  pointerId: number = 0
  data: DragDataConfig = new DragDataConfig()
  preview?: PreviewConfig
  touchPoint?: Position
  extraParams?: string
  callback?: (result: string) => void
}

class CancelDragRequest {
  dragActionId: number = 0
}

class GetDragStatusRequest {
  dragActionId: number = 0
}

// Type definitions for JSON parsing results
class JsonDataConfig {
  type?: string
  content?: string
  mimeType?: string
  abstract?: string
}

class JsonPreviewConfig {
  width?: number
  height?: number
  pixelMap?: string
  text?: string
}

class JsonPosition {
  x?: number
  y?: number
}

class JsonStartDragRequest {
  id?: number
  pointerId?: number
  data?: JsonDataConfig
  preview?: JsonPreviewConfig
  touchPoint?: JsonPosition
  extraParams?: string
  callback?: (result: string) => void
}

class JsonCancelDragRequest {
  dragActionId?: number
}

class JsonGetDragStatusRequest {
  dragActionId?: number
}

class JsonUpdateDropTargetStatusRequest {
  hasEligibleDropTarget?: boolean
}

// DragEvent interface definition (for type conversion)
interface DragEventInterface {
  getTouchPointXToWindow?: () => number
  getTouchPointYToWindow?: () => number
  getX?: () => number
  getY?: () => number
  getWindowX?: () => number
  getWindowY?: () => number
  x?: number
  y?: number
  windowX?: number
  windowY?: number
  getData?: () => unifiedDataChannel.UnifiedData | null
}

/**
 * DragAndDropProxy - Drag and drop proxy class
 *
 * Handles drag and drop requests from Kotlin layer, implements drag and drop functionality
 * by calling HarmonyOS dragController API.
 */
export class DragAndDropProxy {
  private messenger: Messenger
  private uiContext: UIContext | null = null
  private dragAction: dragController.DragAction | null = null
  private dragActionId: number = 0
  private dragging: boolean = false
  private dragCallbacks: Map<number, (result: string) => void> = new Map()
  private latestPointerId: number = 0
  private dragMirrorBuilder: ((width: number, height: number) => void) | null = null
  private dragPreviewBuilder: ((width: number, height: number, base64Data: string) => void) | null = null
  private hasEligibleDropTarget: boolean = false
  private onDropTargetStatusChange: ((hasEligible: boolean) => void) | null = null
  private dragPreview: dragController.DragPreview | null = null

  constructor(messenger: Messenger, uiContext: UIContext | null = null) {
    this.messenger = messenger
    this.uiContext = uiContext

    // Register message handlers
    this.messenger.onReceive("compose.ui.DragAndDrop:startDrag", (message) => this.startDrag(message));
    this.messenger.onReceive("compose.ui.DragAndDrop:cancelDrag", (message) => this.cancelDrag(message));
    this.messenger.onReceive("compose.ui.DragAndDrop:getDragStatus", (message) => this.getDragStatus(message));
    this.messenger.onReceive("compose.ui.DragAndDrop:updateDropTargetStatus", (message) => this.updateDropTargetStatus(message));
  }

  /**
   * Set UIContext (if not provided in constructor)
   */
  public setUIContext(uiContext: UIContext): void {
    this.uiContext = uiContext
  }

  public setDragMirrorBuilder(builder: ((width: number, height: number) => void) | null): void {
    this.dragMirrorBuilder = builder
  }

  public setDragPreviewBuilder(builder: ((width: number, height: number, base64Data: string) => void) | null): void {
    this.dragPreviewBuilder = builder
  }

  public setOnDropTargetStatusChange(callback: ((hasEligible: boolean) => void) | null): void {
    this.onDropTargetStatusChange = callback
  }

  /**
   * Update drop target status
   */
  private updateDropTargetStatus(message: string): string {
    try {
      const jsonObj: JsonUpdateDropTargetStatusRequest = JSON.parse(message) as JsonUpdateDropTargetStatusRequest
      const newHasEligibleDropTarget = jsonObj.hasEligibleDropTarget || false

      // If state hasn't changed, no need to update
      if (this.hasEligibleDropTarget === newHasEligibleDropTarget) {
        return JSON.stringify({ success: true })
      }

      this.hasEligibleDropTarget = newHasEligibleDropTarget

      // Use DragPreview to update background color to indicate status
      if (this.dragPreview) {
        try {
          // Set different colors based on status
          // Show semi-transparent blue when there's an eligible drop target (similar to iOS + indicator)
          // Show transparent when there's no eligible drop target
          const foregroundColor: ResourceColor = this.hasEligibleDropTarget ? '#3300CC00' : Color.Transparent // Semi-transparent blue, softer

          // Use animate method to smoothly transition color changes
          const previewAnimation: dragController.AnimationOptions = {
            duration: 100, // 200ms animation duration
            curve: curves.cubicBezierCurve(0.2, 0, 0, 1) // Smooth curve
          }

          this.dragPreview.animate(previewAnimation, () => {
            this.dragPreview!.setForegroundColor(foregroundColor)
          })
        } catch (e) {
          ComposeLogger.e(TAG, `updateDropTargetStatus: failed to update DragPreview color, error=${e}`)
        }
      } else {
        ComposeLogger.w(TAG, `updateDropTargetStatus: DragPreview not available`)
      }

      // Notify Compose.ets to update @State variable (if needed)
      if (this.onDropTargetStatusChange) {
        this.onDropTargetStatusChange(this.hasEligibleDropTarget)
      }

      return JSON.stringify({ success: true })
    } catch (e) {
      ComposeLogger.e(TAG, `updateDropTargetStatus: error=${e}`)
      return JSON.stringify({ success: false, error: String(e) })
    }
  }

  /**
   * Get current drop target status (for Builder use)
   */
  public getHasEligibleDropTarget(): boolean {
    return this.hasEligibleDropTarget
  }

  public updateTouchEvent(event: TouchEvent): void {
    try {
      const changed = event.changedTouches
      if (changed && changed.length > 0) {
        const pointerId = changed[0].id
        if (pointerId >= 0) {
          this.latestPointerId = pointerId
          return
        }
      }
      const touches = event.touches
      if (touches && touches.length > 0) {
        const pointerId = touches[0].id
        if (pointerId >= 0) {
          this.latestPointerId = pointerId
        }
      }
    } catch (e) {
      ComposeLogger.w(TAG, `updateTouchEvent: failed to capture pointerId, error=${e}`)
    }
  }

  /**
   * Initiate drag operation
   *
   * Message format (JSON):
   * {
   *   "id": number,                    // Drag operation ID
   *   "pointerId": number,             // Touch point ID
   *   "data": {                        // Drag data
   *     "type": "text" | "image" | "file",
   *     "content": string,             // Data content
   *     "mimeType": string             // MIME type
   *   },
   *   "preview": {                     // Preview image configuration (optional)
   *     "width": number,
   *     "height": number,
   *     "pixelMap": string | null     // Base64 encoded pixel map
   *   },
   *   "touchPoint": {                  // Touch point position (optional)
   *     "x": number,
   *     "y": number
   *   }
   * }
   *
   * Return format (JSON):
   * {
   *   "success": boolean,
   *   "error": string | null,
   *   "dragActionId": number | null
   * }
   */
  private startDrag(message: string): string {
    try {
      const jsonObj: JsonStartDragRequest = JSON.parse(message) as JsonStartDragRequest
      const request = new StartDragRequest()
      request.id = jsonObj.id || 0
      request.pointerId = jsonObj.pointerId || 0

      // Parse data
      const dataObj = jsonObj.data
      if (dataObj) {
        request.data.type = dataObj.type || ""
        request.data.content = dataObj.content || ""
        request.data.mimeType = dataObj.mimeType
        request.data.abstract = dataObj.abstract
      }

      // Parse preview
      const previewObj = jsonObj.preview
      if (previewObj) {
        request.preview = new PreviewConfig()
        request.preview.width = previewObj.width || 0
        request.preview.height = previewObj.height || 0
        request.preview.pixelMap = previewObj.pixelMap
        request.preview.text = previewObj.text
      }

      // Parse touchPoint
      const touchPointObj = jsonObj.touchPoint
      if (touchPointObj) {
        request.touchPoint = new Position()
        request.touchPoint.x = touchPointObj.x || 0
        request.touchPoint.y = touchPointObj.y || 0
      }

      request.extraParams = jsonObj.extraParams as string | undefined
      request.callback = jsonObj.callback as ((result: string) => void) | undefined

      const dragId = request.id
      // pointerId is allowed to be 0 (first touch point), don't mistake 0 as invalid value.
      const pointerId = request.pointerId >= 0 ? request.pointerId : this.latestPointerId

      // Check UIContext
      if (!this.uiContext) {
        ComposeLogger.e(TAG, "startDrag: UIContext not available")
        return JSON.stringify({
          success: false,
          error: "UIContext not available",
          dragActionId: null
        })
      }

      // Create drag data
      const unifiedData = this.createUnifiedData(request.data)
      if (!unifiedData) {
        ComposeLogger.e(TAG, "startDrag: failed to create unified data")
        return JSON.stringify({
          success: false,
          error: "Failed to create unified data",
          dragActionId: null
        })
      }

      // Create DragInfo
      const dragInfo: dragController.DragInfo = {
        pointerId: pointerId,
        data: unifiedData,
        extraParams: request.extraParams || ''
      }

      // executeDrag depends on current PointerEvent. Manually setting touchPoint coordinates
      // from upper layer may trigger boundary validation errors on some devices.
      // Here we don't manually set touchPoint, let the system use current pointer context.

      const previewWidth = request.preview?.width || 1
      const previewHeight = request.preview?.height || 1
      try {
        this.dragActionId = dragId
        this.dragging = true
        if (request.callback) {
          this.dragCallbacks.set(dragId, request.callback)
        }

        const customBuilders: Array<CustomBuilder> = []

        // Use CustomBuilder to display preview image
        if (request.preview?.pixelMap && this.dragPreviewBuilder) {
          // Use injected preview Builder (defined in component context, can use Image component)
          // Note: We need to capture current state here, but since CustomBuilder will re-execute
          // on state changes, we need to access this.hasEligibleDropTarget inside the Builder
          const previewBuilder: CustomBuilder = () => {
            if (this.dragPreviewBuilder) {
              this.dragPreviewBuilder(previewWidth, previewHeight, request.preview!.pixelMap!)
            }
          }
          customBuilders.push(previewBuilder)
        } else {
          // No preview image data or Builder, use transparent mirror
          const mirrorBuilder: CustomBuilder = () => {
            if (this.dragMirrorBuilder) {
              this.dragMirrorBuilder(previewWidth, previewHeight)
            }
          }
          customBuilders.push(mirrorBuilder)
        }

        this.dragAction = this.uiContext.getDragController().createDragAction(customBuilders, dragInfo)
        if (!this.dragAction) {
          this.dragging = false
          this.dragCallbacks.delete(dragId)
          return JSON.stringify({
            success: false,
            error: "Failed to create DragAction",
            dragActionId: null
          })
        }

        this.dragAction.on('statusChange', (dragAndDropInfo: dragController.DragAndDropInfo) => {
          this.handleDragStatusChange(dragId, dragAndDropInfo)
        })

        // Reset drop target status
        this.hasEligibleDropTarget = false

        this.dragAction.startDrag()
          .then(() => {
            // Get DragPreview object for dynamically updating background color
            try {
              if (this.uiContext) {
                this.dragPreview = this.uiContext.getDragController().getDragPreview()
              } else {
                ComposeLogger.w(TAG, `startDrag: UIContext not available, cannot get DragPreview`)
              }
            } catch (e) {
              ComposeLogger.e(TAG, `startDrag: failed to get DragPreview, error=${e}`)
            }
          })
          .catch((err: Error) => {
            const message = err.message || String(err)
            ComposeLogger.e(TAG, `startDrag: startDrag failed, dragId=${dragId}, error=${message}`)
            this.notifyDragResult(dragId, {
              success: false,
              error: message,
              status: "ENDED",
              result: "DRAG_FAILED"
            })
            if (this.dragAction) {
              this.dragAction.off('statusChange')
            }
            this.dragAction = null
            this.dragging = false
            this.dragPreview = null
            this.dragCallbacks.delete(dragId)
          })

        return JSON.stringify({
          success: true,
          error: null,
          dragActionId: dragId
        })
      } catch (err) {
        this.dragging = false
        this.dragCallbacks.delete(dragId)
        ComposeLogger.e(TAG, `startDrag: exception=${err}`)
        return JSON.stringify({
          success: false,
          error: err instanceof Error ? err.message : String(err),
          dragActionId: null
        })
      }
    } catch (e) {
      ComposeLogger.e(TAG, `startDrag: parse error=${e}`)
      return JSON.stringify({
        success: false,
        error: e instanceof Error ? e.message : String(e),
        dragActionId: null
      })
    }
  }

  /**
   * Cancel drag operation
   *
   * Message format (JSON):
   * {
   *   "dragActionId": number
   * }
   *
   * Return format (JSON):
   * {
   *   "success": boolean,
   *   "error": string | null
   * }
   */
  private cancelDrag(message: string): string {
    try {
      const jsonObj: JsonCancelDragRequest = JSON.parse(message) as JsonCancelDragRequest
      const request = new CancelDragRequest()
      request.dragActionId = jsonObj.dragActionId || 0
      const dragActionId = request.dragActionId

      if ((this.dragAction && this.dragActionId === dragActionId) || (this.dragging && this.dragActionId === dragActionId)) {
        // Cancel status listener
        if (this.dragAction) {
          this.dragAction.off('statusChange')
        }
        this.dragAction = null
        this.dragging = false
        this.dragPreview = null
        this.dragCallbacks.delete(dragActionId)

        return JSON.stringify({
          success: true,
          error: null
        })
      } else {
        ComposeLogger.w(TAG, `cancelDrag: DragAction not found or ID mismatch, dragActionId=${dragActionId}, currentDragActionId=${this.dragActionId}, hasDragAction=${!!this.dragAction}`)
        return JSON.stringify({
          success: false,
          error: "DragAction not found or ID mismatch"
        })
      }
    } catch (e) {
      ComposeLogger.e(TAG, `cancelDrag: error=${e}`)
      return JSON.stringify({
        success: false,
        error: e instanceof Error ? e.message : String(e)
      })
    }
  }

  /**
   * Get drag status
   *
   * Message format (JSON):
   * {
   *   "dragActionId": number
   * }
   *
   * Return format (JSON):
   * {
   *   "status": "STARTED" | "ENDED" | "NONE",
   *   "result": "DRAG_SUCCESSFUL" | "DRAG_FAILED" | null
   * }
   */
  private getDragStatus(message: string): string {
    try {
      const jsonObj: JsonGetDragStatusRequest = JSON.parse(message) as JsonGetDragStatusRequest
      const request = new GetDragStatusRequest()
      request.dragActionId = jsonObj.dragActionId || 0
      const dragActionId = request.dragActionId

      if ((this.dragAction && this.dragActionId === dragActionId) || (this.dragging && this.dragActionId === dragActionId)) {
        // Drag is in progress
        const response: DragStatusResponse = {
          status: "STARTED",
          result: null
        }
        return JSON.stringify(response)
      } else {
        const response: DragStatusResponse = {
          status: "NONE",
          result: null
        }
        return JSON.stringify(response)
      }
    } catch (e) {
      ComposeLogger.e(TAG, `getDragStatus: error=${e}`)
      return JSON.stringify({
        status: "NONE",
        result: null
      })
    }
  }

  /**
   * Handle drag status change
   */
  private handleDragStatusChange(dragId: number, dragAndDropInfo: dragController.DragAndDropInfo): void {
    if (dragAndDropInfo.status === dragController.DragStatus.STARTED) {
      // Drag has started
      this.notifyDragResult(dragId, {
        success: true,
        error: null,
        status: "STARTED"
      })
    } else if (dragAndDropInfo.status === dragController.DragStatus.ENDED) {
      // Drag has ended
      const result = dragAndDropInfo.event?.getResult()
      // DragResult is an enum type, value 0 means DRAG_SUCCESSFUL, other values mean failure
      const dragResult = result === 0 ? "DRAG_SUCCESSFUL" : "DRAG_FAILED"

      this.notifyDragResult(dragId, {
        success: true,
        error: null,
        status: "ENDED",
        result: dragResult
      })

      // Clean up resources
      if (this.dragAction) {
        this.dragAction.off('statusChange')
        this.dragAction = null
      }
      this.dragging = false
      this.hasEligibleDropTarget = false
      this.dragPreview = null
      this.dragCallbacks.delete(dragId)
    }
  }

  /**
   * Notify drag result to Kotlin layer
   */
  private notifyDragResult(dragId: number, result: DragResult): void {
    const callback = this.dragCallbacks.get(dragId)
    if (callback) {
      callback(JSON.stringify(result))
    }

    // Also send notification via Messenger, Kotlin side can synchronize state accordingly.
    const messengerResult = new DragResultMessage()
    messengerResult.dragId = dragId
    messengerResult.success = result.success
    messengerResult.error = result.error
    messengerResult.status = result.status
    messengerResult.result = result.result
    messengerResult.dragActionId = result.dragActionId
    this.messenger.send("compose.ui.DragAndDrop:dragResult", JSON.stringify(messengerResult))
  }

  /**
   * Create UnifiedData
   */
  private createUnifiedData(dataConfig: DragDataConfig): unifiedDataChannel.UnifiedData | null {
    try {
      if (!dataConfig || !dataConfig.type) {
        ComposeLogger.e(TAG, "createUnifiedData: invalid dataConfig or missing type")
        return null
      }

      const dataType = dataConfig.type as string
      const content = dataConfig.content as string

      switch (dataType) {
        case "text":
          const text = new unifiedDataChannel.PlainText()
          text.textContent = content
          text.abstract = dataConfig.abstract || ''
          const unifiedData = new unifiedDataChannel.UnifiedData(text)
          return unifiedData

        case "image":
          try {
            const imageRecord = new unifiedDataChannel.Image()

            // Handle different types of content: URI, file path, or Base64 data URI
            if (content.startsWith('data:image')) {
              // Base64 data URI, use directly
              imageRecord.imageUri = content
            } else if (content.startsWith('file://') || content.startsWith('http://') || content.startsWith('https://')) {
              // Already in URI format
              imageRecord.imageUri = content
            } else {
              // File path, convert to URI
              try {
                imageRecord.imageUri = fileUri.getUriFromPath(content)
              } catch (e) {
                ComposeLogger.e(TAG, `createUnifiedData: failed to convert image path to URI, path=${content}, error=${e}`)
                return null
              }
            }

            const unifiedData = new unifiedDataChannel.UnifiedData(imageRecord)
            return unifiedData
          } catch (e) {
            ComposeLogger.e(TAG, `createUnifiedData: image type error=${e}`)
            return null
          }

        case "file":
          try {
            const fileRecord = new unifiedDataChannel.File()

            // Handle different types of content: URI or file path
            if (content.startsWith('file://') || content.startsWith('content://') || content.startsWith('http://') || content.startsWith('https://')) {
              // Already in URI format
              fileRecord.uri = content
            } else {
              // File path, convert to URI
              try {
                fileRecord.uri = fileUri.getUriFromPath(content)
              } catch (e) {
                ComposeLogger.e(TAG, `createUnifiedData: failed to convert file path to URI, path=${content}, error=${e}`)
                return null
              }
            }

            // Optional: Set file details
            if (dataConfig.mimeType || dataConfig.abstract) {
              fileRecord.details = {}
              if (dataConfig.mimeType) {
                fileRecord.details['mimeType'] = dataConfig.mimeType
              }
              if (dataConfig.abstract) {
                fileRecord.details['name'] = dataConfig.abstract
              }
            }

            const unifiedData = new unifiedDataChannel.UnifiedData(fileRecord)
            return unifiedData
          } catch (e) {
            ComposeLogger.e(TAG, `createUnifiedData: file type error=${e}`)
            return null
          }

        default:
          ComposeLogger.e(TAG, `createUnifiedData: unknown data type=${dataType}`)
          return null
      }
    } catch (e) {
      ComposeLogger.e(TAG, `createUnifiedData: error=${e}`)
      return null
    }
  }

  /**
   * Handle drop event (called from Compose.ets)
   */
  public handleDropEvent(event: ESObject, eventType: string): void {
    try {
      const eventData = new DropEventData()
      eventData.type = eventType
      const position = new Position()
      const dragEvent = event as DragEventInterface
      // Normalize to px to match Compose hit-test coordinate space.
      position.x = vp2px(this.extractXFromDragEvent(dragEvent))
      position.y = vp2px(this.extractYFromDragEvent(dragEvent))
      eventData.position = position

      eventData.data = this.extractDragData(event)
      if (!eventData.data) {
        ComposeLogger.w(TAG, "handleDropEvent: no data extracted from event")
      }

      // Send event to Kotlin layer via Messenger
      const eventJson = JSON.stringify(eventData)
      const result = this.messenger.send("compose.ui.DragAndDrop:dropEvent", eventJson)
      if (result === null || result === undefined) {
        ComposeLogger.w(TAG, `handleDropEvent: messenger.send returned null/undefined for eventType=${eventType}`)
      }
    } catch (e) {
      ComposeLogger.e(TAG, `handleDropEvent: error=${e}`)
      if (e instanceof Error) {
        ComposeLogger.e(TAG, `handleDropEvent: error message=${e.message}, stack=${e.stack}`)
      }
    }
  }

  /**
   * Handle drag enter event
   */
  public handleDragEnter(event: ESObject): void {
    this.handleDropEvent(event, "enter")
  }

  /**
   * Handle drag leave event
   */
  public handleDragLeave(event: ESObject): void {
    this.handleDropEvent(event, "leave")
  }

  /**
   * Handle drag move event
   */
  public handleDragMove(event: ESObject): void {
    this.handleDropEvent(event, "move")
  }

  /**
   * Handle drag end event
   */
  public handleDragEnd(event: ESObject): void {
    this.handleDropEvent(event, "end")
  }

  /**
   * Extract drag data
   */
  private extractDragData(event: ESObject): DragData | null {
    try {
      const dragEvent = event as DragEventInterface
      if (!dragEvent.getData) {
        ComposeLogger.w(TAG, "extractDragData: getData is unavailable on this event")
        return null
      }
      const unifiedData = dragEvent.getData()
      if (!unifiedData) {
        ComposeLogger.w(TAG, "extractDragData: unifiedData is null")
        return null
      }

      const records: Array<unifiedDataChannel.UnifiedRecord> = unifiedData.getRecords()
      if (records.length === 0) {
        ComposeLogger.w(TAG, "extractDragData: no records found")
        return null
      }

      const record: unifiedDataChannel.UnifiedRecord = records[0]
      const recordType = record.getType()

      // Extract text data
      if (recordType === uniformTypeDescriptor.UniformDataType.PLAIN_TEXT) {
        try {
          const plainText = record as unifiedDataChannel.PlainText
          const dragData = new DragData()
          dragData.type = "text"
          dragData.content = plainText.textContent || ""
          return dragData
        } catch (e) {
          ComposeLogger.e(TAG, `extractDragData: failed to extract text data, error=${e}`)
          return null
        }
      }

      // Extract image data
      if (recordType === uniformTypeDescriptor.UniformDataType.IMAGE) {
        try {
          const imageRecord = record as unifiedDataChannel.Image
          const dragData = new DragData()
          dragData.type = "image"
          dragData.content = imageRecord.imageUri || ""
          return dragData
        } catch (e) {
          ComposeLogger.e(TAG, `extractDragData: failed to extract image data, error=${e}`)
          return null
        }
      }

      // Extract file data
      if (recordType === uniformTypeDescriptor.UniformDataType.FILE) {
        try {
          const fileRecord = record as unifiedDataChannel.File
          const dragData = new DragData()
          dragData.type = "file"
          dragData.content = fileRecord.uri || ""
          // Note: fileRecord.details contains additional metadata like mimeType and name
          // but DragData class currently only has type and content fields
          // If needed in the future, we can extend DragData to include mimeType and abstract
          return dragData
        } catch (e) {
          ComposeLogger.e(TAG, `extractDragData: failed to extract file data, error=${e}`)
          return null
        }
      }

      ComposeLogger.w(TAG, `extractDragData: unsupported recordType=${recordType}`)
      return null
    } catch (e) {
      ComposeLogger.e(TAG, `extractDragData: error=${e}`)
      return null
    }
  }

  private extractXFromDragEvent(event: DragEventInterface): number {
    if (event.getTouchPointXToWindow) return event.getTouchPointXToWindow()
    if (event.getWindowX) return event.getWindowX()
    if (event.getX) return event.getX()
    if (event.windowX !== undefined) return event.windowX
    if (event.x !== undefined) return event.x
    return 0
  }

  private extractYFromDragEvent(event: DragEventInterface): number {
    if (event.getTouchPointYToWindow) return event.getTouchPointYToWindow()
    if (event.getWindowY) return event.getWindowY()
    if (event.getY) return event.getY()
    if (event.windowY !== undefined) return event.windowY
    if (event.y !== undefined) return event.y
    return 0
  }
}

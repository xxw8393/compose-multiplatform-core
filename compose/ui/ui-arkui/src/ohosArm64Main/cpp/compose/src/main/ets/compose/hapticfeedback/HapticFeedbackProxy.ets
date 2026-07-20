import { Messenger } from '../messenger/Messenger';
import { vibrator } from '@kit.SensorServiceKit';
import { BusinessError } from '@kit.BasicServicesKit';
import ComposeLogger from '../logger/ComposeLogger';

const TAG = "HapticFeedbackProxy"

export class HapticFeedbackProxy {
  private messenger: Messenger

  constructor(messenger: Messenger) {
    this.messenger = messenger
    const messageType = "compose.ui.HapticFeedback:perform"
    // Register message handler for haptic feedback requests
    this.messenger.onReceive(messageType, (message) => {
      if (typeof message !== 'string') {
        ComposeLogger.e(TAG, `HapticFeedbackProxy: ERROR - message is not string! actual type=${typeof message}`)
        return ""
      }
      const result = this.performHapticFeedback(message)
      if (result === null || result === undefined) {
        ComposeLogger.w(TAG, `HapticFeedbackProxy: WARNING - performHapticFeedback returned null/undefined, returning empty string`)
        return ""
      }
      return result
    })
  }

  /**
   * Performs haptic feedback based on the message type
   *
   * @param message The haptic feedback type string ("confirm", "reject", "medium", "light", "selection")
   * @returns Empty string as response
   */
  private performHapticFeedback(message: string): string {
    try {
      const feedbackType = (typeof message === 'string') ? message : String(message)

      const effectId = this.getEffectId(feedbackType)

      if (effectId !== null) {
        // Use VibratePreset with preset effectId
        const vibrationEffect: vibrator.VibratePreset = {
          type: 'preset' as 'preset',
          effectId: effectId,
          count: 1
        }
        const vibrationAttribute: vibrator.VibrateAttribute = {
          id: 0,
          usage: 'media' as 'media'
        }

        vibrator.startVibration(vibrationEffect, vibrationAttribute, (error: BusinessError) => {
          if (error) {
            ComposeLogger.e(TAG, `performHapticFeedback: error code=${error.code}`)
            ComposeLogger.e(TAG, `performHapticFeedback: error message=${error.message}`)
          }
        })
      }
    } catch (e) {
      ComposeLogger.e(TAG, `performHapticFeedback: EXCEPTION caught`)
      ComposeLogger.e(TAG, `performHapticFeedback: exception=${e}`)
      if (e instanceof Error) {
        ComposeLogger.e(TAG, `performHapticFeedback: error message=${e.message}`)
        ComposeLogger.e(TAG, `performHapticFeedback: error stack=${e.stack}`)
      }
    }
    return ""
  }

  /**
   * Maps haptic feedback type string to preset effectId
   *
   * Mapping:
   * - "confirm" → 'haptic.notice.success'
   * - "reject" → 'haptic.notice.fail'
   * - "medium" → 'haptic.effect.hard'
   * - "light"/"selection" → 'haptic.effect.soft'
   */
  private getEffectId(type: string): string | null {
    switch (type) {
      case "confirm":
        return 'haptic.notice.success'
      case "reject":
        return 'haptic.notice.fail'
      case "medium":
        return 'haptic.effect.hard'
      case "light":
      case "selection":
        return 'haptic.effect.soft'
      default:
        return null
    }
  }
}

/*
 * Copyright (c) 2026-2026 Huawei Device Co., Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { accessibility } from '@kit.AccessibilityKit';
import { Messenger } from '../messenger/Messenger';
import { ComponentLifecycle, ComponentLifecycleObserver } from '../lifecycle/ComponentLifecycle';
import ComposeLogger from '../logger/ComposeLogger';

const TAG = "A11yStateManager"
const MESSAGE_SET_ENABLED = "compose.ui:Accessibility.setEnabled"
/** Tail debounce: one navigation can fire onNavigationStable several times.
 * Merge those findInitialFocusCandidate ids into one requestFocus. */
const PAGE_UPDATE_DEBOUNCE_MS = 160

/** and Kotlin [ComposeSceneMediator] notifyPageChanged consistent rf offset */
const CMP_ENCODED_ACCESSIBILITY_ID_THRESHOLD = 1_000_000_000

/** ArkTS Strict mode: Anonymous object types and untyped object literals are prohibited, explicit interface */
interface PageNotifyPayload {
  virtualId: number
  requestFocusElementId: number
  skipAccessibilityFocusClear: boolean
}

/** Payload agreed with Kotlin: enabled;extensionCount;source;screenReader;animationReduce;touchMode;seniorMode. */
function buildSetEnabledPayload(
  enabled: boolean,
  extensionCount: number,
  source: string,
  screenReader: boolean = false,
  animationReduce: boolean = false,
  touchMode: string = "0",
  seniorMode: boolean = false
): string {
  return `${enabled ? "true" : "false"};${extensionCount};${source};${screenReader};${animationReduce};${touchMode};${seniorMode}`
}

/**
 * Parse the payload of Kotlin COMPOSE_UI_ACCESSIBILITY_NOTIFY_PAGE_CHANGED.
 */
function parsePageNotifyPayload(raw: string): PageNotifyPayload | undefined {
  const trimmed = (raw ?? "").trim()
  if (trimmed.length === 0) {
    return undefined
  }
  const virtualId = parseInt(trimmed, 10)
  if (Number.isNaN(virtualId) || (virtualId <= 0 && virtualId !== -1)) {
    return undefined
  }
  let requestFocusElementId = virtualId
  let skipAccessibilityFocusClear = false
  const rfMatch = trimmed.match(/(?:^|[;|])rf=([-0-9]+)/)
  if (rfMatch) {
    const rf = parseInt(rfMatch[1], 10)
    if (!Number.isNaN(rf) && rf > 0) {
      requestFocusElementId = rf
      if (rf >= CMP_ENCODED_ACCESSIBILITY_ID_THRESHOLD) {
        skipAccessibilityFocusClear = true
      }
    }
  }
  const out: PageNotifyPayload = {
    virtualId: virtualId,
    requestFocusElementId: requestFocusElementId,
    skipAccessibilityFocusClear: skipAccessibilityFocusClear,
  }
  return out
}

/**
 * Send the current accessibility enabled state to the Kotlin Mediator (compose.ui:Accessibility.setEnabled).
 */
export function syncAccessibilityEnabledToKotlin(
  messenger: Messenger,
  source: string,
  forcedEnabled?: boolean
): void {
  try {
    let enabled = false
    let isScreenReaderEnabled = false
    let isAnimationReduceEnabled = false
    let touchMode: string = "0"
    let isSeniorModeEnabled = false

    if (forcedEnabled !== undefined) {
      enabled = forcedEnabled
      if (enabled) {
        try {
          isScreenReaderEnabled = accessibility.isScreenReaderOpenSync()
          const mode = accessibility.getTouchModeSync()
          touchMode = mode.toString()
        } catch (e) {
          // Ignore sub-state query failures
        }
      }
    } else {
      try {
        const isGlobalEnabled = accessibility.isOpenAccessibilitySync()
        const isTouchGuideEnabled = accessibility.isOpenTouchGuideSync()

        try {
          isScreenReaderEnabled = accessibility.isScreenReaderOpenSync()
          const mode = accessibility.getTouchModeSync()
          touchMode = mode.toString()
        } catch (e) {
          // Ignore sub-state query failures
        }

        enabled = isGlobalEnabled || isTouchGuideEnabled || isScreenReaderEnabled
      } catch (e) {
        // P0 Defense: Fallback to disabled if APIs throw due to system service unbinding
        ComposeLogger.w(TAG, `Query APIs failed during sync, fallback to disabled: ${e}, source=${source}`)
        enabled = false
      }
    }

    const count = enabled ? 1 : 0

    messenger.send(MESSAGE_SET_ENABLED, buildSetEnabledPayload(
      enabled, count, source, isScreenReaderEnabled, isAnimationReduceEnabled, touchMode, isSeniorModeEnabled
    ))
  } catch (e) {
    ComposeLogger.w(TAG, `syncAccessibilityEnabledToKotlin failed: ${e}, source=${source}`)
  }
}

/**
 * Read-only gate for ExportTree owner registration: only a real a11y-tree *consumer*
 * (screen reader / touch guide) justifies handing the FrameNode to
 * OH_ArkUI_GetNodeHandleFromNapiValue. A bare global-a11y flag (e.g. an automation
 * harness activating the node tree without reading) has no consumer to release the
 * FrameNode, so ArkUI holds it and never dispatches OnSurfaceDestroyedCB (dmabuf tail-frame leak).
 */
export function isAccessibilityEnabledSync(): boolean {
  try {
    const isTouchGuideEnabled = accessibility.isOpenTouchGuideSync()
    const isScreenReaderEnabled = accessibility.isScreenReaderOpenSync()
    return isTouchGuideEnabled || isScreenReaderEnabled
  } catch (e) {
    return false
  }
}

/**
 * Process-wide system accessibility listener hub: multiple Compose instances share a single set
 * of accessibility.on callbacks, avoiding duplicate napi_ref under MultiInstance (NotifyJS UAF / SIGSEGV@0x1).
 * retain/release reference counting; stable callback references for accurate off() matching.
 */
class AccessibilitySystemListenerHub {
  private clients: AccessibilityStateManager[] = []
  private attached: boolean = false
  private advancedAttached: boolean = false

  private readonly onA11yStateChange = (_enabled: boolean) => {
    ComposeLogger.i(TAG, `Hub event: accessibilityStateChange clients=${this.clients.length}`)
    this.broadcast('a11yStateEvent')
  }

  private readonly onTouchGuideStateChange = (_enabled: boolean) => {
    ComposeLogger.i(TAG, `Hub event: touchGuideStateChange clients=${this.clients.length}`)
    this.broadcast('touchGuideEvent')
  }

  private readonly onScreenReaderStateChange = (_enabled: boolean) => {
    ComposeLogger.i(TAG, `Hub event: screenReaderStateChange clients=${this.clients.length}`)
    this.broadcast('screenReaderEvent')
  }

  private readonly onTouchModeChange = (_mode: string) => {
    ComposeLogger.i(TAG, `Hub event: touchModeChange clients=${this.clients.length}`)
    this.broadcast('touchModeEvent')
  }

  private broadcast(source: string): void {
    // Snapshot copy: safe against clients disappearing during callback iteration
    const snapshot = this.clients.slice()
    for (let i = 0; i < snapshot.length; i++) {
      snapshot[i].onSystemAccessibilityEvent(source)
    }
  }

  retain(client: AccessibilityStateManager): void {
    if (this.clients.indexOf(client) < 0) {
      this.clients.push(client)
    }
    this.ensureAttached()
  }

  release(client: AccessibilityStateManager): void {
    const next: AccessibilityStateManager[] = []
    for (let i = 0; i < this.clients.length; i++) {
      if (this.clients[i] !== client) {
        next.push(this.clients[i])
      }
    }
    this.clients = next
    if (this.clients.length === 0) {
      this.ensureDetached()
    }
  }

  private ensureAttached(): void {
    if (this.attached) {
      return
    }
    try {
      accessibility.on('accessibilityStateChange', this.onA11yStateChange)
      accessibility.on('touchGuideStateChange', this.onTouchGuideStateChange)
      this.attached = true
      ComposeLogger.i(TAG, `Hub registered base accessibility listeners`)
    } catch (e) {
      ComposeLogger.w(TAG, `Hub failed to register base accessibility listeners: ${e}`)
      return
    }
    try {
      accessibility.on('screenReaderStateChange', this.onScreenReaderStateChange)
      accessibility.on('touchModeChange', this.onTouchModeChange)
      this.advancedAttached = true
    } catch (e) {
      ComposeLogger.w(TAG, `Hub advanced accessibility listeners failed: ${e}`)
      this.advancedAttached = false
    }
  }

  private ensureDetached(): void {
    if (!this.attached) {
      return
    }
    try {
      accessibility.off('accessibilityStateChange', this.onA11yStateChange)
      accessibility.off('touchGuideStateChange', this.onTouchGuideStateChange)
      if (this.advancedAttached) {
        try {
          accessibility.off('screenReaderStateChange', this.onScreenReaderStateChange)
          accessibility.off('touchModeChange', this.onTouchModeChange)
        } catch (_e) {
        }
      }
      ComposeLogger.i(TAG, `Hub unregistered accessibility listeners`)
    } catch (e) {
      ComposeLogger.w(TAG, `Hub failed to unregister accessibility listeners: ${e}`)
    }
    this.attached = false
    this.advancedAttached = false
  }
}

const a11ySystemListenerHub: AccessibilitySystemListenerHub = new AccessibilitySystemListenerHub()

/**
 * Accessibility state management: sync once on page entrance (aboutToAppear);
 * returning from background/settings is triggered by Kotlin onPageShow via
 * compose.ui:Accessibility.requestSync (see ComposeMessengerServices).
 * System accessibility.on is registered via process singleton [a11ySystemListenerHub];
 * instances only retain/release.
 */
export class AccessibilityStateManager implements ComponentLifecycleObserver {
  private messenger: Messenger
  private componentLifecycle: ComponentLifecycle
  private bundleName: string = ""
  private lastDispatchTime: number = 0
  /** Skip exact duplicate payload within 300ms to avoid double-tap/duplicate navigation bursts */
  private lastDispatchPayload: string | undefined = undefined
  private pageUpdateDebounceTimer: number | undefined = undefined
  private pendingPageUpdatePayload: string | undefined = undefined
  /** Target id of the most recent immediate requestFocus, suppressing duplicate focus in flushPageUpdateEvent */
  private lastImmediateRequestFocusId: number = -1
  /** Timestamp (ms) of the most recent immediate requestFocus */
  private lastImmediateRequestFocusTime: number = 0
  /** Guard against duplicate release across aboutToDisappear and dispose */
  private hubRetained: boolean = false

  private isComponentAppeared: boolean = false

  /**
   * Owner refresh callbacks: re-register the ExportTree owner FrameNode when a11y state
   * flips mid-session (screen reader toggled on) or the page returns to foreground after
   * onPageHide released the native node handle (g_nodeHandles cleared). Components register
   * their own reset-and-reregister lambda here.
   */
  private ownerRefreshCallbacks: Array<() => void> = []

  /**
   * Hub fanout entry point: re-check aggregated switches across instance messenger on system a11y state change.
   * Only active/visible instances need to process and forward system a11y events to Kotlin.
   */
  onSystemAccessibilityEvent(source: string): void {
    if (!this.isComponentAppeared) {
      return
    }
    // Avoid single event override: must re-evaluate global|touchGuide|screenReader aggregated state
    syncAccessibilityEnabledToKotlin(this.messenger, source)
    this.notifyOwnerRefresh()
  }

  registerOwnerRefreshCallback(cb: () => void): void {
    if (this.ownerRefreshCallbacks.indexOf(cb) >= 0) {
      return
    }
    this.ownerRefreshCallbacks.push(cb)
  }

  unregisterOwnerRefreshCallback(cb: () => void): void {
    const idx = this.ownerRefreshCallbacks.indexOf(cb)
    if (idx >= 0) {
      this.ownerRefreshCallbacks.splice(idx, 1)
    }
  }

  notifyOwnerRefresh(): void {
    const snapshot = this.ownerRefreshCallbacks.slice()
    for (const cb of snapshot) {
      try {
        cb()
      } catch (e) {
        ComposeLogger.w(TAG, `owner refresh callback failed: ${e}`)
      }
    }
  }

  /**
   * Retain from process hub; leaves attached flag unchanged on failure for retry in next aboutToAppear.
   */
  private attachSystemListeners(): void {
    a11ySystemListenerHub.retain(this)
    this.hubRetained = true
  }

  private detachSystemListeners(): void {
    if (!this.hubRetained) {
      return
    }
    this.hubRetained = false
    a11ySystemListenerHub.release(this)
  }

  constructor(messenger: Messenger, componentLifecycle: ComponentLifecycle, bundleName: string) {
    this.messenger = messenger
    this.componentLifecycle = componentLifecycle
    this.bundleName = bundleName
    this.componentLifecycle.addObserver(this)

    this.attachSystemListeners()
  }

  aboutToAppear(): void {
    this.isComponentAppeared = true
    // When registration fails (system service is not bound, etc.), retry here to keep receiving
    // state change events throughout the page lifecycle.
    this.attachSystemListeners()
    syncAccessibilityEnabledToKotlin(this.messenger, 'appear')
  }

  aboutToDisappear(): void {
    this.isComponentAppeared = false
    // P0 Cleanup: Unconditionally notify Kotlin of accessibility disabled to clean up residual resources
    syncAccessibilityEnabledToKotlin(this.messenger, 'disappearClosed', false)

    if (this.pageUpdateDebounceTimer !== undefined) {
      clearTimeout(this.pageUpdateDebounceTimer)
      this.pageUpdateDebounceTimer = undefined
      this.pendingPageUpdatePayload = undefined
    }
    this.detachSystemListeners()
  }

  /**
   * Send a page refresh event (pageUpdate) to the system.
   * Kotlin calls this from onNavigationStable through Messenger. One navigation may send
   * several payloads; tail debounce keeps only the last one.
   * @param payload string from Kotlin: a virtual id, or `virtual;rf=hostId`. See parsePageNotifyPayload.
   */
  dispatchPageUpdateEvent(payload?: string): void {
    this.pendingPageUpdatePayload = payload
    if (this.pageUpdateDebounceTimer !== undefined) {
      clearTimeout(this.pageUpdateDebounceTimer)
      this.pageUpdateDebounceTimer = undefined
    }
    this.pageUpdateDebounceTimer = setTimeout(() => {
      this.pageUpdateDebounceTimer = undefined
      const raw = this.pendingPageUpdatePayload
      this.pendingPageUpdatePayload = undefined
      this.flushPageUpdateEvent(raw)
    }, PAGE_UPDATE_DEBOUNCE_MS)
  }

  /**
   * Actual delivery: optionally skip the global accessibilityFocusClear; window prompt + requestFocus
   * (rf mapping is preferred for elementId).
   */
  private flushPageUpdateEvent(raw?: string): void {
    try {
      const parsed = parsePageNotifyPayload(raw ?? "")
      if (parsed === undefined) {
        ComposeLogger.w(TAG, `ComposeA11y flushPageUpdateEvent: skip (unparseable payload raw=${raw})`)
        return
      }
      const virtualId = parsed.virtualId
      const requestFocusElementId = parsed.requestFocusElementId
      const skipAccessibilityFocusClear = parsed.skipAccessibilityFocusClear

      const now = Date.now()
      const rawKey = (raw ?? "").trim()
      if (this.lastDispatchPayload === rawKey && (now - this.lastDispatchTime) < 300) {
        ComposeLogger.d(
          TAG,
          `ComposeA11y flushPageUpdateEvent: ignored redundant call (payload=${rawKey}, delta=${now - this.lastDispatchTime}ms)`,
        )
        return
      }
      this.lastDispatchTime = now
      this.lastDispatchPayload = rawKey

      ComposeLogger.i(
        TAG,
        `ComposeA11y flushPageUpdateEvent start: virtualId=${virtualId} requestFocusElementId=${requestFocusElementId} ` +
          `skipFocusClear=${skipAccessibilityFocusClear} bundle=${this.bundleName}`,
      )

      const bundleName = this.bundleName

      if (!skipAccessibilityFocusClear) {
        accessibility.sendAccessibilityEvent({
          type: 'accessibilityFocusClear',
          bundleName: bundleName,
          triggerAction: 'common',
          elementId: 1,
        } as accessibility.EventInfo).catch(() => {})
      } else {
        ComposeLogger.d(TAG, `ComposeA11y flushPageUpdateEvent: skipped accessibilityFocusClear (CMP mapped requestFocus path)`)
      }

      accessibility.sendAccessibilityEvent({
        type: 'textUpdate',
        bundleName: bundleName,
        triggerAction: 'common',
        elementId: 1,
        windowUpdateType: 'bounds',
      } as accessibility.EventInfo).catch(() => {})

      accessibility.sendAccessibilityEvent({
        type: 'textUpdate',
        bundleName: bundleName,
        triggerAction: 'common',
        elementId: 1,
        windowUpdateType: 'active',
      } as accessibility.EventInfo).catch(() => {})

      accessibility.sendAccessibilityEvent({
        type: 'textUpdate',
        bundleName: bundleName,
        triggerAction: 'common',
        elementId: 1,
        windowUpdateType: 'focus',
      } as accessibility.EventInfo).catch(() => {})

      if (requestFocusElementId > 0) {
        // Suppress double focus: Skip if immediate requestFocus has sent a request to the same node within 500 ms.
        // A hover on a native node sends requestFocus at once. The same frame, Kotlin also sends pageUpdate.
        // debounce: after flushPageUpdateEvent, sending the same id again reads the screen twice (cursor shakes).
        const nowMs = Date.now()
        const recentDuplicate =
          this.lastImmediateRequestFocusId === requestFocusElementId &&
          nowMs - this.lastImmediateRequestFocusTime < 500
        if (recentDuplicate) {
          ComposeLogger.d(
            TAG,
            `ComposeA11y flushPageUpdateEvent: suppressed duplicate requestFocus (id=${requestFocusElementId}, ` +
            `delta=${nowMs - this.lastImmediateRequestFocusTime}ms)`,
          )
        } else {
          accessibility.sendAccessibilityEvent({
            type: 'requestFocusForAccessibility',
            bundleName: bundleName,
            triggerAction: 'common',
            elementId: requestFocusElementId,
          } as accessibility.EventInfo).then(() => {
            ComposeLogger.i(TAG, `ComposeA11y flushPageUpdateEvent: requestFocus for ID=${requestFocusElementId} SUCCESS`)
          }).catch((err: Error) => {
            ComposeLogger.e(TAG, `ComposeA11y flushPageUpdateEvent: requestFocus for ID=${requestFocusElementId} FAILED, error: ${err}`)
          })
        }
      }
    } catch (e) {
      ComposeLogger.e(TAG, `ComposeA11y flushPageUpdateEvent fatal error: ${e}`)
    }
  }

  /**
   * Request focus immediately (often used to reverse query to the ArkUI node directly cut focus)
   */
  public requestFocusForAccessibility(targetId: number): void {
    try {
      // Record this immediate requestFocus and use it for flushPageUpdateEvent to prevent double
      // focusing on the same node within a short period of time.
      this.lastImmediateRequestFocusId = targetId
      this.lastImmediateRequestFocusTime = Date.now()
      accessibility.sendAccessibilityEvent({
        type: 'requestFocusForAccessibility',
        bundleName: this.bundleName,
        triggerAction: 'common',
        elementId: targetId,
      } as accessibility.EventInfo).then(() => {
        ComposeLogger.i(TAG, `ComposeA11y immediate requestFocus for ID=${targetId} SUCCESS`)
      }).catch((err: Error) => {
        ComposeLogger.e(TAG, `ComposeA11y immediate requestFocus for ID=${targetId} FAILED, error: ${err}`)
      })
    } catch (e) {
      ComposeLogger.e(TAG, `ComposeA11y requestFocusForAccessibility fatal error: ${e}`)
    }
  }

  /**
   * Gets a list of accessibility extensions that are currently enabled.
   * Due to SDK type limitations, an array of underlying objects is now returned.
   */
  public getAccessibilityExtensionListSync(): Array<object> {
    try {
      // Temporarily return null, pending confirmation of correct enumeration value of AbilityState
      return []
    } catch (e) {
      return []
    }
  }
}

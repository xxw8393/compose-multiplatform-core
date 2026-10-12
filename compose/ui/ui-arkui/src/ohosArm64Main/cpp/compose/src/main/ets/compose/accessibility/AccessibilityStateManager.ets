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
/** 尾部去抖：Kotlin 稳定扫描可能对同一轮导航触发多次 onNavigationStable（不同 findInitialFocusCandidate id），合并为一次原生 requestFocus。 */
const PAGE_UPDATE_DEBOUNCE_MS = 160

/** 与 Kotlin [ComposeSceneMediator] notifyPageChanged 的 rf 偏移一致 */
const CMP_ENCODED_ACCESSIBILITY_ID_THRESHOLD = 1_000_000_000

/** ArkTS 严格模式：禁止匿名对象类型与无类型对象字面量，须显式 interface */
interface PageNotifyPayload {
  virtualId: number
  requestFocusElementId: number
  skipAccessibilityFocusClear: boolean
}

/** 与 Kotlin 约定：enabled;extensionCount;source;screenReader;animationReduce;touchMode;seniorMode。 */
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
 * 解析 Kotlin [COMPOSE_UI_ACCESSIBILITY_NOTIFY_PAGE_CHANGED] 载荷。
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
 * 同步当前无障碍启用状态到 Kotlin Mediator（compose.ui:Accessibility.setEnabled）。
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
 * 无障碍状态管理：进入页（aboutToAppear）同步一次；从后台/设置返回时的重查由 Kotlin onPageShow 发
 * compose.ui:Accessibility.requestSync 触发（见 ComposeMessengerServices）。
 */
export class AccessibilityStateManager implements ComponentLifecycleObserver {
  private messenger: Messenger
  private componentLifecycle: ComponentLifecycle
  private bundleName: string = ""
  private lastDispatchTime: number = 0
  /** 与上一轮完全相同的原始载荷且在 300ms 内则跳过，避免双击/重复导航连发 */
  private lastDispatchPayload: string | undefined = undefined
  private pageUpdateDebounceTimer: number | undefined = undefined
  private pendingPageUpdatePayload: string | undefined = undefined
  /** 最近一次 immediate requestFocus 的目标 id，用于抑制 flushPageUpdateEvent 对同一节点的重复对焦 */
  private lastImmediateRequestFocusId: number = -1
  /** 最近一次 immediate requestFocus 的时间戳（ms） */
  private lastImmediateRequestFocusTime: number = 0
  /**
   * 系统 a11y 事件是否注册成功。注册失败（系统服务未绑定/旧 SDK）时保持 false，
   * 由下一次 [aboutToAppear] 重试；否则该页面生命周期内将收不到任何状态变化事件。
   */
  private systemListenerAttached: boolean = false

  private readonly onA11yStateChange = (enabled: boolean) => {
    ComposeLogger.i(TAG, `Event: accessibilityStateChange -> ${enabled}`)
    // 不做单事件强制：必须重查 global|touchGuide|screenReader 的综合结果，否则「只切其中一个子项」
    // 时会把仍开启的无障碍同步成 false，触发 Kotlin 侧全局软关（读屏在 CMP 区域失效）。
    syncAccessibilityEnabledToKotlin(this.messenger, 'a11yStateEvent')
  }

  private readonly onTouchGuideStateChange = (enabled: boolean) => {
    ComposeLogger.i(TAG, `Event: touchGuideStateChange -> ${enabled}`)
    syncAccessibilityEnabledToKotlin(this.messenger, 'touchGuideEvent')
  }

  private readonly onScreenReaderStateChange = (enabled: boolean) => {
    ComposeLogger.i(TAG, `Event: screenReaderStateChange -> ${enabled}`)
    syncAccessibilityEnabledToKotlin(this.messenger, 'screenReaderEvent')
  }

  private readonly onTouchModeChange = (mode: string) => {
    ComposeLogger.i(TAG, `Event: touchModeChange -> ${mode}`)
    // touchModeChange triggers status sync with latest values
    syncAccessibilityEnabledToKotlin(this.messenger, 'touchModeEvent')
  }

  /**
   * 注册系统 a11y 状态监听。幂等：已注册直接返回；注册失败不置标志，留给下次 aboutToAppear 重试。
   */
  private attachSystemListeners(): void {
    if (this.systemListenerAttached) {
      return
    }
    try {
      accessibility.on('accessibilityStateChange', this.onA11yStateChange)
      accessibility.on('touchGuideStateChange', this.onTouchGuideStateChange)

      // 尝试注册高级状态监听（部分 SDK 可能不存在，不影响基础监听）
      try {
        accessibility.on('screenReaderStateChange', this.onScreenReaderStateChange)
        accessibility.on('touchModeChange', this.onTouchModeChange)
      } catch (e) {
        ComposeLogger.w(TAG, `Advanced accessibility listeners failed: ${e}`)
      }
      this.systemListenerAttached = true
      ComposeLogger.i(TAG, `Registered accessibility listeners`)
    } catch (e) {
      ComposeLogger.w(TAG, `Failed to register accessibility listeners: ${e}`)
    }
  }

  private detachSystemListeners(): void {
    if (!this.systemListenerAttached) {
      return
    }
    this.systemListenerAttached = false
    try {
      accessibility.off('accessibilityStateChange', this.onA11yStateChange)
      accessibility.off('touchGuideStateChange', this.onTouchGuideStateChange)
      try {
        accessibility.off('screenReaderStateChange', this.onScreenReaderStateChange)
        accessibility.off('touchModeChange', this.onTouchModeChange)
      } catch (e) {}
      ComposeLogger.i(TAG, `Unregistered accessibility listeners`)
    } catch (e) {
      ComposeLogger.w(TAG, `Failed to unregister accessibility listeners: ${e}`)
    }
  }

  constructor(messenger: Messenger, componentLifecycle: ComponentLifecycle, bundleName: string) {
    this.messenger = messenger
    this.componentLifecycle = componentLifecycle
    this.bundleName = bundleName
    this.componentLifecycle.addObserver(this)

    this.attachSystemListeners()
  }

  aboutToAppear(): void {
    // 注册失败（系统服务未绑定等）时在此重试，避免整个页面生命周期收不到状态变化事件。
    this.attachSystemListeners()
    syncAccessibilityEnabledToKotlin(this.messenger, 'appear')
  }

  aboutToDisappear(): void {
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
   * 向系统发送原生页面刷新事件（pageUpdate）。
   * 经 Messenger 从 Kotlin onNavigationStable 调用；同一轮导航可能连发不同载荷，此处做尾部去抖后只执行一次。
   * @param payload Kotlin 发来的字符串：纯虚拟 id 或 `virtual;rf=hostId`（见 [parsePageNotifyPayload]）。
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
   * 实际下发：可选跳过全局 accessibilityFocusClear；窗口提示 + requestFocus（elementId 优先使用 rf 映射）。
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
        // 抑制双重对焦：若 immediate requestFocus 在 500ms 内已对同一节点发送过请求，则跳过。
        // 场景：hover 命中原生节点 → immediate requestFocus；同一帧 Kotlin 也发 pageUpdate，
        // debounce 后 flushPageUpdateEvent 再发一次相同 id → 读屏收到两次对焦，光标抖动。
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
   * 立即请求焦点（常用于反向查询到 ArkUI 节点时直接强切焦点）
   */
  public requestFocusForAccessibility(targetId: number): void {
    try {
      // 记录本次 immediate requestFocus，用于 flushPageUpdateEvent 防止短时间内对同一节点双重对焦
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
   * 获取当前启用的无障碍扩展列表。
   * 由于 SDK 类型限制，目前返回基础对象数组。
   */
  public getAccessibilityExtensionListSync(): Array<object> {
    try {
      // 暂时返回空，待确认 AbilityState 正确枚举值
      return []
    } catch (e) {
      return []
    }
  }
}

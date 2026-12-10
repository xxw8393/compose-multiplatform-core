/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { FrameCallback } from '@kit.ArkUI';
import { hilog, hiTraceMeter } from '@kit.PerformanceAnalysisKit';
import { displaySync } from '@kit.ArkGraphics2D';
import { InternalArkUIViewController } from 'libcompose_arkui_utils.so';
import { LTPO_DIAGNOSTICS_ENABLED as LTPO_DIAGNOSTICS_BUILD_ENABLED } from './LtpoDiagnosticsConfig';

class RenderFrameCallback extends FrameCallback {
  renderNodeUIView :InternalArkUIViewController | null = null

  onFrame(frameTimeNanos: number) {
    this.renderNodeUIView?.onFrame(frameTimeNanos)
  }
  onIdle(timeLeftInNano: number): void {
    this.renderNodeUIView?.onIdle(timeLeftInNano)
  }
}

class LtpoVoteManager {
  private static readonly DEFAULT_FPS = 60
  private static readonly FPS_72 = 72
  private static readonly FPS_90 = 90
  private static readonly TOUCH_FPS = 120

  private touchVote = false
  private translateFrameRate = 0
  private animateFrameRate = 0
  private businessFrameRate = 0

  hasTouchVote(): boolean { return this.touchVote }

  setTouchVote(active: boolean): void {
    this.touchVote = active
  }

  clearAutomaticVotes(): void {
    this.touchVote = false
    this.translateFrameRate = 0
    this.animateFrameRate = 0
  }

  setTranslateVote(frameRate: number): void {
    this.translateFrameRate = this.clampFrameRate(Math.round(frameRate))
  }

  clearTranslateVote(): void {
    this.translateFrameRate = 0
  }

  setAnimateVote(frameRate: number): void {
    this.animateFrameRate = this.clampFrameRate(Math.round(frameRate))
  }

  clearAnimateVote(): void {
    this.animateFrameRate = 0
  }

  setBusinessVote(frameRate: number): void {
    this.businessFrameRate = this.clampFrameRate(Math.round(frameRate))
  }

  clearBusinessVote(): void {
    this.businessFrameRate = 0
  }

  hasTranslateVote(): boolean {
    return this.translateFrameRate > 0
  }

  hasAnimateVote(): boolean {
    return this.animateFrameRate > 0
  }

  hasBusinessVote(): boolean {
    return this.businessFrameRate > 0
  }

  resolveExpectedFrameRate(): number {
    if (this.businessFrameRate > 0) {
      return this.businessFrameRate
    }
    return Math.max(this.touchVote ? LtpoVoteManager.TOUCH_FPS : 0,
      this.translateFrameRate, this.animateFrameRate)
  }

  getTranslateFrameRate(): number {
    return this.translateFrameRate
  }

  getAnimateFrameRate(): number {
    return this.animateFrameRate
  }

  getBusinessFrameRate(): number {
    return this.businessFrameRate
  }

  resolveTranslateFrameRate(velocityPxPerSecond: number, densityScale: number): number {
    if (velocityPxPerSecond <= 0) {
      return 0
    }
    const velocityMmPerSecond = this.resolveTranslateVelocityMmPerSecond(
      velocityPxPerSecond,
      densityScale
    )
    if (velocityMmPerSecond > 800) {
      return LtpoVoteManager.FPS_90
    }
    if (velocityMmPerSecond > 77) {
      return LtpoVoteManager.TOUCH_FPS
    }
    if (velocityMmPerSecond > 46) {
      return LtpoVoteManager.FPS_90
    }
    if (velocityMmPerSecond > 10) {
      return LtpoVoteManager.FPS_72
    }
    return LtpoVoteManager.DEFAULT_FPS
  }

  resolveTranslateVelocityMmPerSecond(
    velocityPxPerSecond: number,
    densityScale: number
  ): number {
    let velocityMmPerSecond = velocityPxPerSecond
    if (densityScale > 0) {
      velocityMmPerSecond = velocityPxPerSecond / (densityScale * 160)
      velocityMmPerSecond *= 25.4
    }
    return velocityMmPerSecond
  }

  private clampFrameRate(frameRate: number): number {
    return Math.max(24, Math.min(frameRate, LtpoVoteManager.TOUCH_FPS))
  }
}

interface DisplaySyncFrameRateRange {
  expected: number;
  min: number;
  max: number;
}

/** Read-only diagnostic snapshot of successful DisplaySync operations, not measured screen FPS. */
export class LtpoVoteStatus {
  readonly currentFrameRate: number
  readonly lastFrameRate: number
  readonly withdrawalCount: number
  readonly source: string
  readonly state: string

  constructor(currentFrameRate: number = 0, lastFrameRate: number = 0,
    withdrawalCount: number = 0, source: string = 'none', state: string = 'waiting') {
    this.currentFrameRate = currentFrameRate
    this.lastFrameRate = lastFrameRate
    this.withdrawalCount = withdrawalCount
    this.source = source
    this.state = state
  }
}

type LtpoVoteObserver = (status: LtpoVoteStatus) => void

export class RenderFrameManager {
  private static managers = new Map<string, RenderFrameManager>()
  private static observers = new Map<string, Set<LtpoVoteObserver>>()

  /** Optional diagnostics. Unsubscribe when the observing host leaves the page. */
  static observeVotes(controllerId: string, observer: LtpoVoteObserver): () => void {
    let listeners = RenderFrameManager.observers.get(controllerId)
    if (listeners === undefined) {
      listeners = new Set<LtpoVoteObserver>()
      RenderFrameManager.observers.set(controllerId, listeners)
    }
    listeners.add(observer)
    const manager = RenderFrameManager.managers.get(controllerId)
    const status = manager?.voteStatus() ?? new LtpoVoteStatus()
    if (manager !== undefined) manager.lastObservedStatus = manager.statusKey(status)
    RenderFrameManager.notifyObserver(observer, status)
    return () => {
      const current = RenderFrameManager.observers.get(controllerId)
      current?.delete(observer)
      if (current?.size === 0) RenderFrameManager.observers.delete(controllerId)
    }
  }

  private static notifyObserver(observer: LtpoVoteObserver, status: LtpoVoteStatus): void {
    // Diagnostic consumers must not interrupt voting or other observers.
    try { observer(status) } catch (error) {
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.error(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'vote observer failed')
      }
    }
  }

  private static readonly DOMAIN = 0x0000
  private static readonly TAG = 'CMP_LTPO'
  private static readonly LTPO_DIAGNOSTICS_ENABLED = LTPO_DIAGNOSTICS_BUILD_ENABLED
  private static readonly TRANSLATE_VOTE_TTL_MS = 160
  private static readonly ANIMATE_VOTE_TTL_MS = 160

  private controllerId = ''
  private lastVotedFrameRate = 0
  private withdrawalCount = 0
  private lastVoteSource = 'none'
  private voteSubmissionFailed = false
  private lastObservedStatus = ''
  private frameCallback = new RenderFrameCallback()
  private context: UIContext
  private sync: displaySync.DisplaySync
  private nodeIdSet = new Set<number>()
  private isSyncStart = false
  private isDisposed = false
  private ltpoVoteManager = new LtpoVoteManager()
  private lastAppliedExpected = -1
  private hostActive = true
  private translateVoteTimeoutId: number | undefined = undefined
  private animateVoteTimeoutId: number | undefined = undefined

  constructor(context: UIContext, sync: displaySync.DisplaySync) {
    this.context = context
    this.sync = sync
    this.applyFrameRateRangeIfNeeded()
  }

  /** Associates this manager with the existing CMP instance ID; does not submit a vote. */
  setControllerId(controllerId: string): void {
    if (this.isDisposed || this.controllerId === controllerId) return
    if (RenderFrameManager.managers.get(this.controllerId) === this) {
      RenderFrameManager.managers.delete(this.controllerId)
    }
    this.controllerId = controllerId
    RenderFrameManager.managers.set(controllerId, this)
    this.lastObservedStatus = ''
    this.publishVoteStatus()
  }

  private resolveVoteSource(): string {
    if (this.ltpoVoteManager.hasBusinessVote()) return 'business'
    if (this.ltpoVoteManager.hasTouchVote()) return 'touch'
    return 'motion'
  }

  private voteStatus(): LtpoVoteStatus {
    const state = this.voteSubmissionFailed ? 'error' : this.isDisposed ? 'disposed' :
      this.isSyncStart ? 'voting' : this.withdrawalCount > 0 ? 'withdrawn' : 'idle'
    return new LtpoVoteStatus(this.isSyncStart ? this.lastVotedFrameRate : 0,
      this.lastVotedFrameRate, this.withdrawalCount, this.lastVoteSource, state)
  }

  private statusKey(status: LtpoVoteStatus): string {
    return `${status.currentFrameRate}/${status.lastFrameRate}/${status.withdrawalCount}/${status.source}/${status.state}`
  }

  private publishVoteStatus(): void {
    if (RenderFrameManager.managers.get(this.controllerId) !== this) return
    const listeners = RenderFrameManager.observers.get(this.controllerId)
    if (listeners === undefined || listeners.size === 0) return
    const status = this.voteStatus()
    const key = this.statusKey(status)
    if (key === this.lastObservedStatus) return
    this.lastObservedStatus = key
    listeners.forEach((observer: LtpoVoteObserver): void => {
      RenderFrameManager.notifyObserver(observer, status)
    })
  }

  setCallbackController(UIView :InternalArkUIViewController) {
    this.setControllerId(UIView.getId())
    this.frameCallback.renderNodeUIView = UIView
    // First-frame kick (postFrameCallback) is fusion-specific behavior — see
    // FusionRenderFrameManager.setCallbackController override in fusionRenderer/ComposeNode.ets.
    // Skia self-rendering does not use this code path (skiarender/Compose.ets has its own pump).
  }

  postFrameCallback() {
    if (this.isDisposed) {
      return
    }
    this.applyFrameRateRangeIfNeeded()
    this.context.postFrameCallback(this.frameCallback)
  }

  enableFrameCallback(id: number) {
    if (this.isDisposed) {
      return
    }
    this.nodeIdSet.add(id)
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'enableFrameCallback id=%{public}d size=%{public}d', id, this.nodeIdSet.size)
    }
    this.applyFrameRateRangeIfNeeded()
  }

  disableFrameCallback(id: number) {
    if (this.isDisposed) {
      return
    }
    this.nodeIdSet.delete(id)
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'disableFrameCallback id=%{public}d size=%{public}d', id, this.nodeIdSet.size)
    }
  }

  setHostActive(active: boolean) {
    if (this.isDisposed || this.hostActive === active) return
    this.hostActive = active
    if (!active) {
      this.clearTranslateVoteReset()
      this.clearAnimateVoteReset()
      this.ltpoVoteManager.clearAutomaticVotes()
    }
    this.applyFrameRateRangeIfNeeded()
  }

  // This is already a demand-qualified vote, not a raw touch event.
  voteTouchFrameRate(active: boolean) {
    if (this.isDisposed) return
    this.ltpoVoteManager.setTouchVote(active)
    this.applyFrameRateRangeIfNeeded()
  }

  voteTranslateVelocity(pxPerSecond: number, densityScale: number) {
    if (this.isDisposed || !this.hostActive || !Number.isFinite(pxPerSecond) || !Number.isFinite(densityScale)) {
      return
    }
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      const traceName = `CMP_LTPO:translateVote:px=${Math.round(pxPerSecond)}`
      hiTraceMeter.startTrace(traceName, 1)
      try {
        this.applyTranslateVelocityVote(pxPerSecond, densityScale)
      } finally {
        hiTraceMeter.finishTrace(traceName, 1)
      }
    } else {
      this.applyTranslateVelocityVote(pxPerSecond, densityScale)
    }
  }

  private applyTranslateVelocityVote(pxPerSecond: number, densityScale: number) {
    const velocityMmPerSecond = this.ltpoVoteManager.resolveTranslateVelocityMmPerSecond(
      pxPerSecond,
      densityScale
    )
    const translateFrameRate = this.ltpoVoteManager.resolveTranslateFrameRate(
      pxPerSecond,
      densityScale
    )
    if (translateFrameRate <= 0) {
      return
    }
    this.ltpoVoteManager.setTranslateVote(translateFrameRate)
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      hilog.info(
        RenderFrameManager.DOMAIN,
        RenderFrameManager.TAG,
        'translate vote velocityPxPerSecond=%{public}s velocityMmPerSecond=%{public}s densityScale=%{public}s expected=%{public}d',
        pxPerSecond.toString(),
        velocityMmPerSecond.toString(),
        densityScale.toString(),
        translateFrameRate
      )
    }
    this.scheduleTranslateVoteReset()
    this.applyFrameRateRangeIfNeeded()
  }

  voteAnimateFrameRate(frameRate: number) {
    if (this.isDisposed || !this.hostActive || !Number.isFinite(frameRate)) {
      return
    }
    const sanitizedFrameRate = Math.round(frameRate)
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      const traceName = `CMP_LTPO:animateVote:fps=${sanitizedFrameRate}`
      hiTraceMeter.startTrace(traceName, 1)
      try {
        this.applyAnimateFrameRateVote(sanitizedFrameRate)
      } finally {
        hiTraceMeter.finishTrace(traceName, 1)
      }
    } else {
      this.applyAnimateFrameRateVote(sanitizedFrameRate)
    }
  }

  voteBusinessFrameRate(frameRate: number) {
    if (this.isDisposed || !Number.isFinite(frameRate)) return
    const requestedFrameRate = Math.round(frameRate)
    if (requestedFrameRate === 0) {
      this.ltpoVoteManager.clearBusinessVote()
    } else if (requestedFrameRate >= 24 && requestedFrameRate <= 120) {
      this.ltpoVoteManager.setBusinessVote(requestedFrameRate)
    } else {
      return
    }
    this.applyFrameRateRangeIfNeeded()
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG,
        'business vote requested=%{public}d effective=%{public}d',
        requestedFrameRate, this.ltpoVoteManager.resolveExpectedFrameRate())
    }
  }

  private applyAnimateFrameRateVote(sanitizedFrameRate: number) {
      if (sanitizedFrameRate <= 0) {
        this.ltpoVoteManager.clearAnimateVote()
        this.clearAnimateVoteReset()
        if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
          hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'animate vote clear')
        }
        this.applyFrameRateRangeIfNeeded()
        return
      }
      this.ltpoVoteManager.setAnimateVote(sanitizedFrameRate)
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(
          RenderFrameManager.DOMAIN,
          RenderFrameManager.TAG,
          'animate vote expected=%{public}d translate=%{public}d',
          sanitizedFrameRate,
          this.ltpoVoteManager.getTranslateFrameRate()
        )
      }
      this.scheduleAnimateVoteReset()
      this.applyFrameRateRangeIfNeeded()
  }

  onDispose() {
    if (this.isDisposed) {
      return
    }
    this.isDisposed = true
    this.frameCallback.renderNodeUIView = null
    if (this.isSyncStart) {
      this.sync.stop()
      this.isSyncStart = false
      this.withdrawalCount++
      this.voteSubmissionFailed = false
      this.publishVoteStatus()
    }
    this.clearTranslateVoteReset()
    this.clearAnimateVoteReset()
    this.nodeIdSet.clear()
    this.publishVoteStatus()
    if (RenderFrameManager.managers.get(this.controllerId) === this) {
      RenderFrameManager.managers.delete(this.controllerId)
    }
  }

  private applyFrameRateRangeIfNeeded() {
    if (this.isDisposed) return
    const expected = this.hostActive ? this.ltpoVoteManager.resolveExpectedFrameRate() : 0
    if (expected === 0) {
      if (this.isSyncStart) {
        this.sync.stop()
        this.isSyncStart = false
        this.withdrawalCount++
        this.voteSubmissionFailed = false
        if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
          hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'vote withdrawn: sync.stop')
        }
      }
      this.lastAppliedExpected = 0
      this.voteSubmissionFailed = false
      this.publishVoteStatus()
      return
    }
    if (this.isSyncStart && !this.voteSubmissionFailed && expected === this.lastAppliedExpected) {
      this.lastVoteSource = this.resolveVoteSource()
      this.publishVoteStatus()
      return
    }
    const range: DisplaySyncFrameRateRange =
      { expected: expected, min: 0, max: 120 }
    if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
      const traceName = `CMP_LTPO:applyRange:expected=${expected}:applied=${expected}`
      hiTraceMeter.startTrace(traceName, 1)
      try {
        this.applyFrameRateRange(expected, range)
      } finally {
        hiTraceMeter.finishTrace(traceName, 1)
      }
    } else {
      this.applyFrameRateRange(expected, range)
    }
  }

  private applyFrameRateRange(
    expected: number,
    range: DisplaySyncFrameRateRange
  ) {
    try {
      this.sync.setExpectedFrameRateRange(range)
      this.sync.start()
      this.isSyncStart = true
      this.lastAppliedExpected = expected
      this.lastVotedFrameRate = expected
      this.lastVoteSource = this.resolveVoteSource()
      this.voteSubmissionFailed = false
      this.publishVoteStatus()
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(
          RenderFrameManager.DOMAIN,
          RenderFrameManager.TAG,
          'apply range expected=%{public}d appliedExpected=%{public}d min=%{public}d max=%{public}d nodeSize=%{public}d isSyncStart=%{public}s translate=%{public}d animate=%{public}d',
          expected,
          expected,
          range.min,
          range.max,
          this.nodeIdSet.size,
          this.isSyncStart.toString(),
          this.ltpoVoteManager.getTranslateFrameRate(),
          this.ltpoVoteManager.getAnimateFrameRate()
        )
      }
    } catch (error) {
      this.voteSubmissionFailed = true
      this.publishVoteStatus()
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.error(
          RenderFrameManager.DOMAIN,
          RenderFrameManager.TAG,
          'setExpectedFrameRateRange failed expected=%{public}d appliedExpected=%{public}d error=%{public}s',
          expected,
          expected,
          JSON.stringify(error)
        )
      }
    }
  }

  protected scheduleVoteTimeout(callback: () => void, delayMs: number): number {
    return setTimeout(callback, delayMs)
  }

  protected cancelVoteTimeout(id: number): void {
    clearTimeout(id)
  }

  private scheduleTranslateVoteReset() {
    this.clearTranslateVoteReset()
    this.translateVoteTimeoutId = this.scheduleVoteTimeout(() => {
      this.translateVoteTimeoutId = undefined
      this.ltpoVoteManager.clearTranslateVote()
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'translate vote expired')
      }
      this.applyFrameRateRangeIfNeeded()
    }, RenderFrameManager.TRANSLATE_VOTE_TTL_MS)
  }

  private clearTranslateVoteReset() {
    if (this.translateVoteTimeoutId !== undefined) {
      this.cancelVoteTimeout(this.translateVoteTimeoutId)
      this.translateVoteTimeoutId = undefined
    }
  }

  private scheduleAnimateVoteReset() {
    this.clearAnimateVoteReset()
    this.animateVoteTimeoutId = this.scheduleVoteTimeout(() => {
      this.animateVoteTimeoutId = undefined
      this.ltpoVoteManager.clearAnimateVote()
      if (RenderFrameManager.LTPO_DIAGNOSTICS_ENABLED) {
        hilog.info(RenderFrameManager.DOMAIN, RenderFrameManager.TAG, 'animate vote expired')
      }
      this.applyFrameRateRangeIfNeeded()
    }, RenderFrameManager.ANIMATE_VOTE_TTL_MS)
  }

  private clearAnimateVoteReset() {
    if (this.animateVoteTimeoutId !== undefined) {
      this.cancelVoteTimeout(this.animateVoteTimeoutId)
      this.animateVoteTimeoutId = undefined
    }
  }
}

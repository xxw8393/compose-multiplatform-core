# CMP LTPO demand-based voting

[中文](../guides/ltpo-demand-optimization-user-manual.md)

## Overview

The update adds per-instance business voting and requests 120 FPS only when CMP has rendering work during touch or within 100 ms of the last release. Finishing the work clears the touch vote immediately. At 100 ms after release the instance loses touch eligibility. Skia and Fusion share these rules.

This guide includes the code directly responsible for these changes. See the [framework guide](ltpo-framework-complete-user-manual.md) for scroll and animation velocity bands, renewal and expiry.

The excerpts describe `develop-1.12.2-OH` and the LTPO changes developed from commit `74c8bf1b7eec49693f5dd6edc2e516fe814f9814`.

## Scope

The public API accepts integers from 24 to 120 on the UI thread. Opt in to `ExperimentalTencentComposeUiApi` and obtain the controller from `LocalBusinessFrameRateVoteController.current` in the target instance. The demo requests 72 FPS.

## Voting rules

Contents

- [1. Vote sources](#ltpo-section-1)
- [2. Computing and clearing votes](#ltpo-section-2)
- [3. Arbitration and withdrawal](#ltpo-section-3)

<a id="ltpo-section-1"></a>

### 1. Vote sources

| Source | Change | How the rate is chosen | How it is cleared |
| --- | --- | --- | --- |
| **Business** | Public per-instance request, update and release | Request 24–120 FPS. The highest business vote takes precedence over automatic votes. | Release the handle. A hidden host suspends output. Dispose clears all handles. |
| **Touch rendering** | Touch makes rendering demand eligible for a vote | Request 120 while eligible work is pending. | Clear immediately after drawing if no work remains, at 100 ms after release, on hide or on disposal. |
| **Scroll** | Uses existing velocity reports | Map mm/s to 60, 72, 90 or 120. | Expire 160 ms after the last valid velocity report. |
| **Animation** | Uses existing speed calculations and aggregation | Use physical speed, progress per second or explicit FPS. Take the maximum across the instance. | Remove the token on completion or cancellation. ArkTS also expires its vote after 160 ms without an update. |

Ordinary rendering requests produce a touch vote only during touch eligibility. Business votes are independent of rendering demand. Release them when the business activity ends. Standard InfiniteTransition currently has no automatic, independent animation vote.

<a id="ltpo-section-2"></a>

### 2. Computing and clearing votes

#### 2.1 Request, update and release business votes

The public API returns a handle for each request. Use update to change its rate and release to end it.

[BusinessFrameRateVote.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/BusinessFrameRateVote.kt#L30).

```kotlin
@ExperimentalTencentComposeUiApi
interface BusinessFrameRateVoteController {
    /**
     * Starts a vote in the inclusive range 24..120 frames per second.
     *
     * Release the returned handle when the business requirement ends.
     */
    fun requestFrameRate(expectedFramesPerSecond: Int): BusinessFrameRateVote
}
```

[BusinessFrameRateVote.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/BusinessFrameRateVote.kt#L41).

```kotlin
@ExperimentalTencentComposeUiApi
interface BusinessFrameRateVote {
    /** Updates this vote to a value in the inclusive range 24..120 frames per second. */
    fun updateFrameRate(expectedFramesPerSecond: Int)

    /** Releases this vote. Repeated calls are ignored. */
    fun release()
}
```

The controller validates 24–120 FPS, stores the value under a new token and recalculates. A disposed instance returns an inactive handle.

[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L34).

```kotlin
    override fun requestFrameRate(expectedFramesPerSecond: Int): BusinessFrameRateVote {
        validateBusinessFrameRate(expectedFramesPerSecond)
        if (isDisposed) return ReleasedBusinessFrameRateVote

        val token = nextToken++
        votes[token] = expectedFramesPerSecond
        dispatchResolvedFrameRate()
        return VoteHandle(owner = this, token = token)
    }
```

The handle forwards updates and release to its owning instance. Release detaches the owner so repeated releases have no effect. Each instance has its own handles.

[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L87).

```kotlin
    private class VoteHandle(
        private var owner: OhosBusinessFrameRateVoteController?,
        private val token: Long,
    ) : BusinessFrameRateVote {
        override fun updateFrameRate(expectedFramesPerSecond: Int) {
            validateBusinessFrameRate(expectedFramesPerSecond)
            owner?.update(token, expectedFramesPerSecond)
        }

        override fun release() {
            owner?.release(token)
            owner = null
        }
    }
```

The controller updates or removes the corresponding token and considers the remaining votes.

[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L68).

```kotlin
    private fun update(token: Long, expectedFramesPerSecond: Int) {
        validateBusinessFrameRate(expectedFramesPerSecond)
        if (isDisposed || token !in votes) return
        votes[token] = expectedFramesPerSecond
        dispatchResolvedFrameRate()
    }
```

[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L75).

```kotlin
    private fun release(token: Long) {
        if (isDisposed || votes.remove(token) == null) return
        dispatchResolvedFrameRate()
    }
```

Take the highest business vote in the instance, or zero when all handles have been released. Zero is an internal signal. Call release to withdraw a public request.

[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L80).

```kotlin
    private fun dispatchResolvedFrameRate(force: Boolean = false) {
        val resolvedFrameRate = if (isActive) votes.values.maxOrNull() ?: 0 else 0
        if (!force && resolvedFrameRate == lastDispatchedFrameRate) return
        frameRateSink?.invoke(resolvedFrameRate)
        lastDispatchedFrameRate = resolvedFrameRate
    }
```

When hidden, the controller sets isActive to false and outputs zero while retaining the handle table. Reactivation outputs the highest unreleased request. Business handles have no 100 ms timeout.

[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L44).

```kotlin
    fun setActive(active: Boolean) {
        if (isDisposed || isActive == active) return
        isActive = active
        dispatchResolvedFrameRate()
    }
```

ArkTS clears the business vote on zero and records valid positive rates. It immediately recalculates. Releasing 72 restores an active touch vote of 120. If no other source remains, it stops DisplaySync.

[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L400).

```typescript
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
```

#### 2.2 Touch eligibility and immediate withdrawal

Touch is eligible while any contact is down and for less than 100 ms after the final release. A render request in this interval enables 120 FPS. A draw that finishes without further demand clears the touch vote immediately. `TOUCH_UP_WINDOW_MILLIS=100` limits eligibility after release.

- `touchActive` records whether at least one contact is down.
- `eligibleUntil` is the deadline 100 ms after the final release.
- `voting` records whether the touch vote is active. Changes trigger a notification.
- `cancelTimer` cancels the release-window timer. Holding a finger down requires no timer.

At touch-down, an already pending draw qualifies. The final release sets the deadline. The current vote continues to follow rendering demand.

[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L41).

```kotlin
    fun onTouchActive(active: Boolean, hasPendingRenderRequest: Boolean = false) {
        if (disposed || !hostActive || touchActive == active) return
        touchActive = active
        if (active) {
            cancelExpiry()
            eligibleUntil = Long.MIN_VALUE
            // A request queued before DOWN may still be waiting for the first frame.
            if (hasPendingRenderRequest) onRenderRequest() else clearVote()
        } else {
            eligibleUntil = nowMillis() + TOUCH_UP_WINDOW_MILLIS
            if (voting) scheduleExpiry(TOUCH_UP_WINDOW_MILLIS)
        }
    }
```

Every render request checks eligibility. A vote started after release expires at the same fixed deadline.

[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L55).

```kotlin
    fun onRenderRequest() {
        if (disposed || !hostActive) return
        val now = nowMillis()
        if (!touchActive && now >= eligibleUntil) {
            clearVote()
            return
        }
        setVoting(true)
        if (!touchActive && cancelTimer == null) scheduleExpiry(eligibleUntil - now)
    }
```

When a draw completes, clear touch immediately if no further work is pending. Otherwise keep the vote until work finishes or the post-release window ends.

[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L66).

```kotlin
    fun onRenderCompleted(hasPendingRenderRequest: Boolean) {
        if (disposed || !hostActive) return
        if (!hasPendingRenderRequest || (!touchActive && nowMillis() >= eligibleUntil)) {
            clearVote()
        }
    }
```

At 100 ms after the last release the window closes. New render requests do not extend it.

[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L94).

```kotlin
    private fun scheduleExpiry(delayMillis: Long) {
        val scheduledGeneration = generation
        cancelTimer =
            schedule(delayMillis) {
                if (disposed || !hostActive || scheduledGeneration != generation) return@schedule
                cancelTimer = null
                val remaining = eligibleUntil - nowMillis()
                if (remaining > 0) scheduleExpiry(remaining) else setVoting(false)
            }
    }
```

Clearing a vote cancels its timer and increments `generation` so old callbacks cannot affect later votes. `onVoteChanged(false)` updates ArkTS, which reevaluates the other sources.

[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L111).

```kotlin
    private fun clearVote() {
        cancelExpiry()
        setVoting(false)
    }
```

[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L116).

```kotlin
    private fun cancelExpiry() {
        generation++
        cancelTimer?.invoke()
        cancelTimer = null
    }
```

[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L122).

```kotlin
    private fun setVoting(active: Boolean) {
        if (voting == active) return
        voting = active
        onVoteChanged(active)
    }
```

| Event | Result |
| --- | --- |
| Request at touch-down, draw finishes at 16 ms with no further work | Withdraw at 16 ms. |
| Animation keeps requesting another frame while a contact remains down | Keep the touch vote and suppress duplicate submissions. |
| Request 30 ms after release, draw finishes at 40 ms with no further work | Withdraw at 40 ms after release. |
| Request 90 ms after release and work still pending at 100 ms | Clear touch at 100 ms. Drawing continues. |

An active 120 FPS touch vote takes precedence over lower automatic rates. Clearing it immediately exposes the remaining motion votes. A positive business vote still has priority.

#### 2.3 Reporting rendering demand in Skia and Fusion

Skia invalidate reaches the base method through its dispatcher. Synchronous requestSyncRefresh uses the same onRenderRequest hook. Fusion reports a request before coalescing repeated invalidations so the touch controller sees those requests too.

[ArkUIViewController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/arkui/ArkUIViewController.kt#L941).

```kotlin
    override fun invalidate() {
        onRenderRequest()
        invalid = true
        frameController?.requireFrameCallback("invalidate")
    }
```

[FusionRendererStrategyImpl.kt](../../compose/ui/ui/src/ohosMain/fusionRenderer/kotlin/androidx/compose/ui/platform/FusionRendererStrategyImpl.kt#L245).

```kotlin
    override fun invalidate() {
        if (
            !container.isActive() ||
            container.surfaceCallbacksClosed ||
            container.nativeSurfaceHasBeenDestroyed
        ) return
        container.onRenderRequest()
        if (container.fusionRendererInvalid) return
        container.fusionRendererInvalid = true
        context.frameMgr?.postFrameCallback()
        if (context.frameMgr == null) {
            kLog.w("FusionRendererFrameDispatcher invalidate skipped: frameMgr is null")
        }
    }
```

The container forwards rendering requests to the touch controller. A VSync callback alone does not qualify.

[ComposeArkUIViewContainer.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/window/ComposeArkUIViewContainer.kt#L268).

```kotlin
    internal override fun onRenderRequest() {
        touchFrameRateVoteController.onRenderRequest()
    }
```

Both backends report draw completion in the container's `onDraw()` finally block. Fusion reads `fusionRendererInvalid`. Skia calls `hasPendingRenderRequest()`. When animations await another frame or snapshots require drawing, the scene calls the backend's invalidate through updateInvalidations. Ordinary coroutine work does not retain touch votes. Drawing on an independent native Surface does not set the CMP flags.

[ComposeArkUIViewContainer.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/window/ComposeArkUIViewContainer.kt#L272).

```kotlin
    private fun hasPendingLtpoRenderRequest(): Boolean {
        val pendingFrame =
            if (rendererBackendIdExplicitlySet) {
                frameDispatcher.hasPendingRenderRequest()
            } else {
                hasPendingRenderRequest()
            }
        // Pending backend requests include invalidations from animations awaiting the next frame.
        if (OhosLtpoDiagnostics.TRACE_ENABLED) {
            OhosTrace.traceValue("compose:ltpo:pending_frame", if (pendingFrame) 1L else 0L)
            OhosTrace.traceValue(
                "compose:ltpo:pending_scene_work",
                if (mediator?.scene?.hasInvalidations() == true) 1L else 0L,
            )
        }
        return pendingFrame
    }
```

[ComposeArkUIViewContainer.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/window/ComposeArkUIViewContainer.kt#L1116).

```kotlin
    override fun onDraw(canvas: Canvas?, timestamp: Long, targetTimestamp: Long) {
        try {
            if (frameDispatcher.requiresPostDrawFlush()) {
                drawPipeline.onDraw(canvas, id, timestamp, targetTimestamp)
            } else {
                val t0 = currentNanoTime()
                drawPipeline.onDraw(canvas, id, timestamp, targetTimestamp)
                FramePipelineMetrics.recordFusionRecordOnly(
                    controllerId = id,
                    composeRecordNs = currentNanoTime() - t0,
                )
            }
        } finally {
            if (OhosLtpoDiagnostics.TRACE_ENABLED) {
                OhosTrace.traceSync("compose:ltpo:render_completed") {
                    touchFrameRateVoteController.onRenderCompleted(hasPendingLtpoRenderRequest())
                }
            } else {
                touchFrameRateVoteController.onRenderCompleted(hasPendingLtpoRenderRequest())
            }
        }
    }
```

#### 2.4 Clear eligibility when the host becomes hidden

Hiding the page or Surface first suspends ArkTS submissions, then clears touch and suspends business output. This prevents a temporary automatic 120 vote while a business vote of 72 is being withdrawn.

[ComposeArkUIViewContainer.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/window/ComposeArkUIViewContainer.kt#L290).

```kotlin
    private fun updateLtpoHostActive() {
        val active = ltpoPageVisible && ltpoSurfaceVisible && !ltpoDisposed
        // Close the submission gate before clearing individual votes.
        if (!active) ltpoFrameRateController?.setHostActive(false)
        touchFrameRateVoteController.setHostActive(active)
        businessFrameRateVoteController.setActive(active)
        if (active) ltpoFrameRateController?.setHostActive(true)
    }
```

The touch controller clears eligibility and timers and advances its generation. A callback from an earlier generation cannot clear a new vote. The business controller retains unreleased requests.

[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L73).

```kotlin
    fun setHostActive(active: Boolean) {
        if (disposed || hostActive == active) return
        hostActive = active
        if (!active) clear()
    }
```

[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L105).

```kotlin
    private fun clear() {
        touchActive = false
        eligibleUntil = Long.MIN_VALUE
        clearVote()
    }
```

[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L111).

```kotlin
    private fun clearVote() {
        cancelExpiry()
        setVoting(false)
    }

    private fun cancelExpiry() {
        generation++
        cancelTimer?.invoke()
        cancelTimer = null
    }
```

<a id="ltpo-section-3"></a>

### 3. Arbitration and withdrawal

#### 3.1 Prefer business votes, then the highest automatic vote

Use a positive business vote if one exists. Otherwise take the highest of touch, scrolling and animation. When business requests 72 and touch requests 120, the result is **72**.

The following function implements that decision for the instance.

[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L92).

```typescript
  resolveExpectedFrameRate(): number {
    if (this.businessFrameRate > 0) {
      return this.businessFrameRate
    }
    return Math.max(this.touchVote ? LtpoVoteManager.TOUCH_FPS : 0,
      this.translateFrameRate, this.animateFrameRate)
  }
```

#### 3.2 Recalculate after clearing touch

Kotlin onVoteChanged reaches the following ArkTS method. Passing false clears the touch vote and recalculates with any business, scroll or animation votes that remain.

[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L331).

```typescript
  voteTouchFrameRate(active: boolean) {
    if (this.isDisposed) return
    this.ltpoVoteManager.setTouchVote(active)
    this.applyFrameRateRangeIfNeeded()
  }
```

#### 3.3 Stop DisplaySync when no eligible vote remains

The manager handles three cases.

1. The host is hidden or the result is zero. Call `sync.stop()` if running.
2. The rate matches the last successful submission, DisplaySync is running and no submission has since failed. Skip the duplicate.
3. The value changed, DisplaySync stopped, or a submission failed. Submit the expected range again.

Checking isSyncStart allows 120 → stop → 120 to start again. After touch expires, a remaining animation vote of 60 takes effect. An active business vote of 72 retains precedence.

[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L464).

```typescript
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
```

For a positive rate, `applyFrameRateRange()` calls `sync.setExpectedFrameRateRange(range)` and `sync.start()`. See the [framework guide, section 3](ltpo-framework-complete-user-manual.md#ltpo-section-3) for the implementation. Both backends use the same manager. Stopping the vote leaves normal CMP drawing active.

## Usage notes

- The update changes business votes, demand-based touch and the handling of a zero result. Scroll and animation keep their velocity bands and 160 ms expiry.
- The 100 ms eligibility deadline runs from the last touch release. The timing of the callback depends on UI thread scheduling. A business vote of 72 overrides an automatic vote of 120.

## Common questions

| Question | Rule |
| --- | --- |
| Can touch request 120 without rendering demand? | No. Existing business, scroll or animation votes may still apply. |
| Does DisplaySync always stop after 100 ms? | The touch vote ends. DisplaySync stops only if all other votes are also zero. |
| Does releasing business 72 clear all votes? | The highest remaining automatic vote takes effect. |
| Why can a running infinite animation show no vote? | Standard InfiniteTransition does not automatically submit an independent animation vote. |

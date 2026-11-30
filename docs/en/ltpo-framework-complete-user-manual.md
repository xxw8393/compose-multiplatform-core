# CMP LTPO frame-rate voting

[中文](../guides/ltpo-framework-complete-user-manual.md)

## Overview

Each CMP instance tracks four vote sources. **Business requests have priority.** Without a business request the highest touch, scroll or animation rate wins. A hidden host or an instance without an effective vote stops its system request.

The following sections describe how votes are created, updated, withdrawn and combined. The [demand-based voting guide](ltpo-demand-optimization-user-manual.md) describes the changes to touch and business voting.

The excerpts describe `develop-1.12.2-OH` and the LTPO changes developed from commit `74c8bf1b7eec49693f5dd6edc2e516fe814f9814`.

## Scope

The policy applies to Skia and Fusion. Votes specify expected FPS. An internal zero clears a request. The system chooses the display refresh rate. Each instance maintains its own state on the UI thread.

## Voting rules

Contents

- [1. Vote sources](#ltpo-section-1)
- [2. Computing and clearing each vote](#ltpo-section-2)
- [3. Choosing the final vote](#ltpo-section-3)

<a id="ltpo-section-1"></a>

### 1. Vote sources

| Source | Trigger | Calculation | Withdrawal |
| --- | --- | --- | --- |
| **Business** | An application calls `requestFrameRate()` | Highest outstanding request in the range 24–120 for this instance | Release the handle. Hiding suspends submission and disposal clears all requests. |
| **Touch** | A CMP draw is pending or requested while a contact is down or within 100 ms after the last release | 120 FPS | Clear immediately after a draw with no further demand, at the release deadline, on hide or on disposal. |
| **Scroll** | A supported fling or programmatic scroll reports speed | Physical speed in mm/s selects 60, 72, 90 or 120 FPS | Clear on hide or after 160 ms without a valid speed update. |
| **Animation** | A supported `Animatable`, `animate*AsState`, `Transition` or explicit reporting API provides an update | Physical speed, normalized progress or explicit FPS, aggregated by maximum | Remove the token on completion or cancellation. The ArkTS aggregate expires after 160 ms without updates. |

Touch creates a period of eligibility. A draw outside this period cannot create a touch vote. A drag can produce simultaneous touch and scroll votes.

**Standard `InfiniteTransition` does not automatically submit a separate animation vote.** The 60 FPS cap applies to animation reports explicitly marked `isInfinite=true`. The demo’s purple spinner can therefore keep drawing after the touch vote expires and the panel shows no vote.

<a id="ltpo-section-2"></a>

### 2. Computing and clearing each vote

#### 2.1 Business requests and handles

Obtain `LocalBusinessFrameRateVoteController.current` inside the instance. `requestFrameRate(72)` returns a handle. `updateFrameRate()` changes its request and `release()` ends it. The public API accepts integers from 24 to 120.

[BusinessFrameRateVote.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/BusinessFrameRateVote.kt#L77).

```kotlin
internal fun validateBusinessFrameRate(expectedFramesPerSecond: Int) {
    require(expectedFramesPerSecond in 24..120) {
        "Business frame rate must be in the inclusive range 24..120: " + expectedFramesPerSecond
    }
}
```

Each request stores the supplied rate under a new token, then recomputes the effective business rate.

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

The controller stores requests in `votes[token]` and dispatches their maximum. Hiding the host produces a zero output while preserving the map. An unchanged aggregate skips duplicate dispatch. ArkTS combines this business result with the automatic sources.

[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L80).

```kotlin
    private fun dispatchResolvedFrameRate(force: Boolean = false) {
        val resolvedFrameRate = if (isActive) votes.values.maxOrNull() ?: 0 else 0
        if (!force && resolvedFrameRate == lastDispatchedFrameRate) return
        frameRateSink?.invoke(resolvedFrameRate)
        lastDispatchedFrameRate = resolvedFrameRate
    }
```

Releasing a token removes one request and recomputes the maximum. The business output falls to zero when the final handle is released. Business votes have no time-based expiry.

[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L75).

```kotlin
    private fun release(token: Long) {
        if (isDisposed || votes.remove(token) == null) return
        dispatchResolvedFrameRate()
    }
```

With A requesting 72 and B requesting 90, the business result is 90. Releasing B restores 72 and releasing A clears the business source. Any positive business result overrides an automatic touch vote of 120.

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

Completing a draw without further demand clears the vote immediately. A backend invalidation for an animation’s next frame can keep it active until demand ends or the deadline arrives. Ordinary scene coroutine work does not keep the touch vote active.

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

#### 2.3 Scrolling: convert velocity to millimetres per second

Fling, animateScrollBy, animated positioning in lazy lists and pagers, and snap scrolling report velocity. The reporting API takes the absolute value of finite velocities and ignores zero. It uses a valid explicit or instance density, or 2.76 if neither is available.

`mm/s = pixels/s ÷ (densityScale × 160) × 25.4`

[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L135).

```typescript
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
```

| Speed v (mm/s) | Scroll vote (FPS) |
| --- | ---: |
| 0 < v ≤ 10 | 60 |
| 10 < v ≤ 46 | 72 |
| 46 < v ≤ 77 | 90 |
| 77 < v ≤ 800 | 120 |
| v > 800 | 90 |

Above 800 mm/s the current implementation returns to 90 FPS. The function below shows the boundaries.

[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L112).

```typescript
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
```

Each positive report restarts the 160 ms timer. A zero velocity does not clear the vote immediately. When the timer expires, the manager sets `translateFrameRate` to zero and recalculates the result.

[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L554).

```typescript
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
```

#### 2.4 Animation: calculate each rate and combine votes by token

Integrated animations call `reportLtpoAnimationVelocity` on each frame. Offset, Size, IntOffset, IntSize and Rect use the Euclidean length of the velocity vector in pixels per second. Other types divide that length by the distance between the start and end vectors to obtain progress per second.

The demo animates a Float from zero to one over two seconds. Its easing curve changes the progress per second, so the requested rate can change during the animation.

[LtpoAnimationTracking.kt](../../compose/animation/animation-core/src/commonMain/kotlin/androidx/compose/animation/core/LtpoAnimationTracking.kt#L28).

```kotlin
@OptIn(ExperimentalTencentComposeUiApi::class)
internal fun <T, V : AnimationVector> reportLtpoAnimationVelocity(
    token: Any,
    typeConverter: TwoWayConverter<T, V>,
    initialValue: T,
    targetValue: T,
    velocityVector: V,
) {
    val velocityMagnitude = vectorMagnitude(velocityVector)
    if (!velocityMagnitude.isFinite() || velocityMagnitude <= 0f) {
        clearLtpoAnimationFrameRate(token)
        return
    }

    when (targetValue) {
        is Offset,
        is Size,
        is IntOffset,
        is IntSize,
        is Rect,
        -> {
            reportLtpoAnimationPhysicalVelocity(
                token = token,
                pxPerSecond = velocityMagnitude,
            )
        }

        else -> {
            val initialVector = typeConverter.convertToVector(initialValue)
            val targetVector = typeConverter.convertToVector(targetValue)
            val totalDistance = vectorDistance(initialVector, targetVector)
            if (!totalDistance.isFinite() || totalDistance <= 0f) {
                clearLtpoAnimationFrameRate(token)
                return
            }
            reportLtpoAnimationNormalizedVelocity(
                token = token,
                progressPerSecond = velocityMagnitude / totalDistance,
            )
        }
    }
}
```

Physical velocities use the same conversion and bands as scrolling. For normalized progress, rates up to 0.8 per second request 60 FPS, rates above 0.8 up to 2.5 request 72, and higher rates request 90. Callers of `reportLtpoAnimationFrameRate` provide FPS directly. Both paths use the same validation and aggregation.

[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L192).

```kotlin
    private fun mapPhysicalVelocityToFrameRate(velocityMmPerSecond: Float): Int =
        when {
            velocityMmPerSecond > 800f -> FRAME_RATE_90
            velocityMmPerSecond > 77f -> MAX_FRAME_RATE
            velocityMmPerSecond > 46f -> FRAME_RATE_90
            velocityMmPerSecond > 10f -> FRAME_RATE_72
            else -> DEFAULT_FRAME_RATE
        }

    private fun mapNormalizedVelocityToFrameRate(progressPerSecond: Float): Int =
        when {
            progressPerSecond > 2.5f -> FRAME_RATE_90
            progressPerSecond > 0.8f -> FRAME_RATE_72
            else -> DEFAULT_FRAME_RATE
        }
```

Positive animation votes are limited to 24–120 FPS. An explicit `isInfinite=true` caps that animation at 60. Business votes and other animations retain their own rates. Zero or a negative value clears the corresponding animation vote.

[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L166).

```kotlin
    private fun sanitizeFrameRate(frameRate: Int, isInfinite: Boolean): Int {
        if (frameRate <= 0) {
            return 0
        }
        val cappedFrameRate = if (isInfinite) {
            minOf(frameRate, INFINITE_FRAME_RATE_CAP)
        } else {
            frameRate
        }
        return cappedFrameRate.coerceIn(MIN_FRAME_RATE, MAX_FRAME_RATE)
    }
```

A validated positive rate is stored under the animation token. A zero result removes the token. Each update recalculates the instance animation vote.

[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L46).

```kotlin
    fun reportFrameRate(
        token: Any,
        frameRate: Int,
        rateType: LtpoAnimationRateType,
        isInfinite: Boolean,
    ) {
        val sanitizedFrameRate = sanitizeFrameRate(frameRate, isInfinite)
        if (sanitizedFrameRate <= 0) {
            clearFrameRate(token)
            return
        }

        activeVotes[token] = AnimationVote(
            frameRate = sanitizedFrameRate,
            rateType = rateType,
            isInfinite = isInfinite,
        )
        reportAggregatedFrameRate("update")
    }
```

The highest FPS among the instance's animation tokens wins. `rateType.priority` breaks ties between equal rates.

[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L131).

```kotlin
    private fun reportAggregatedFrameRate(reason: String) {
        val aggregatedFrameRate = activeVotes.values
            .maxWithOrNull(
                compareBy<AnimationVote> { it.frameRate }
                    .thenBy { it.rateType.priority }
            )
            ?.frameRate ?: 0

        dispatchAggregatedFrameRate(aggregatedFrameRate, reason)
    }
```

A changed rate is sent immediately. A subsequent report at the same rate refreshes the vote once at least 80 ms have elapsed since the last dispatch. This requires a new report from the animation.

[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L142).

```kotlin
    private fun dispatchAggregatedFrameRate(frameRate: Int, reason: String) {
        val nowMillis = currentTimeMillis()
        val elapsedMillis = nowMillis - lastDispatchTimeMillis
        val frameRateChanged = frameRate != lastDispatchedFrameRate
        val keepAliveDue = frameRate > 0 &&
            !frameRateChanged &&
            (elapsedMillis >= ANIMATION_VOTE_KEEPALIVE_MS || elapsedMillis < 0L)

        if (!frameRateChanged && !keepAliveDue) {
            return
        }

        val dispatchReason = if (frameRateChanged) "changed" else "keepAlive"
        if (OhosLtpoDiagnostics.LOG_ENABLED) {
            kLog.i(
                "CMP_LTPO_ANIM aggregate reason=$reason fps=$frameRate",
                "active=${activeVotes.size} dispatch=$dispatchReason elapsedMs=$elapsedMillis"
            )
        }
        onAnimateFrameRate(frameRate)
        lastDispatchedFrameRate = frameRate
        lastDispatchTimeMillis = nowMillis
    }
```

Animation votes are cleared at two levels.

1. **Kotlin removes the animation token.** Animatable calls endAnimation on completion or cancellation. Transition clears its token on completion or removal. The remaining tokens are combined again. Removing the last token reports zero.
2. **ArkTS clears the aggregate animation vote.** A zero report clears it immediately. Each positive report restarts a 160 ms timer. Expiry clears the ArkTS vote. Kotlin manages the individual tokens separately.

[Animatable.kt](../../compose/animation/animation-core/src/commonMain/kotlin/androidx/compose/animation/core/Animatable.kt#L361).

```kotlin
    private fun endAnimation() {
        // Reset velocity
        internalState.apply {
            velocityVector.reset()
            lastFrameTimeNanos = AnimationConstants.UnspecifiedTime
        }
        clearLtpoAnimationVelocity(this)
        isRunning = false
    }
```

[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L117).

```kotlin
    fun clearFrameRate(token: Any) {
        if (activeVotes.remove(token) != null) {
            reportAggregatedFrameRate("clear")
        }
    }
```

[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L418).

```typescript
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
```

[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L573).

```typescript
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
```

<a id="ltpo-section-3"></a>

### 3. Choosing the final vote

#### 3.1 Combine vote sources for one instance

Let B be the highest business vote, T the touch vote (0 or 120), S the scroll vote and A the highest animation vote.

- When the host is hidden, stop this instance's system vote.
- When the host is visible and B > 0, **request B**.
- When the host is visible and B = 0, **request max(T, S, A)**.
- When the resulting rate is zero, stop this instance's vote. The system selects the display rate.

The manager checks the business vote first and otherwise takes the highest framework vote.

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

| Business B | Touch T | Scroll S | Animation A | Result |
| ---: | ---: | ---: | ---: | --- |
| 72 | 120 | 90 | 60 | **72 (business)** |
| 0 | 120 | 90 | 60 | 120 |
| 0 | 0 | 90 | 60 | 90 |
| 0 | 0 | 0 | 60 | 60 |
| 0 | 0 | 0 | 0 | No vote. Stop DisplaySync. |

After a business vote of 72 is released, an active touch vote results in 120. If touch has expired and an animation still requests 60, the result is 60. Clearing one source leaves the remaining sources eligible.

#### 3.2 Submit or withdraw the result

`applyFrameRateRangeIfNeeded()` stops voting when the host is hidden or no votes remain. It skips a duplicate only while DisplaySync is running and the last submission succeeded. Otherwise it submits `{ expected, min: 0, max: 120 }`. After a stop, a new 120 request is submitted even when the previous active rate was also 120.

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

The following function submits a positive vote to DisplaySync. It records the new rate after both setExpectedFrameRateRange and start succeed. An exception sets the error state and the next arbitration retries the submission.

[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L502).

```typescript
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
```

#### 3.3 Host visibility

The host is active when the page and Surface are visible and the instance has not been disposed. Hiding it suspends submissions, clears touch state and suspends business vote output. ArkTS clears automatic votes and their timers. Business handles survive until released or disposed, and can vote again when the host becomes active.

[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L319).

```typescript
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
```

## Usage notes

- After removing a touch, scroll or animation vote, recompute the result and stop only when no votes remain. Release business votes explicitly.
- Business votes take precedence within one instance. Framework votes use their maximum. The system chooses the display refresh rate after considering requests from individual instances.
- Standard InfiniteTransition currently has no automatic animation vote. The 60 FPS cap applies to explicitly reported infinite animations.

## Common questions

| Question | Answer |
| --- | --- |
| Why clear touch while a finger is down? | Drawing has finished and no further draw is pending. |
| Why can an animation run with no vote? | Standard InfiniteTransition has no independent automatic vote. Withdrawing a vote leaves normal drawing active. |

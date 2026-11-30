# Demand-based LTPO touch voting on OHOS

[中文](../design/ltpo-demand-voting-design.md)

Each CMP instance tracks business, touch, scroll and animation votes. Business has priority. In its absence, the highest automatic vote wins. A hidden host or an instance with no votes withdraws its system request. Skia and Fusion use the same policy.

## Components and call order

| Component | Responsibility |
| --- | --- |
| `OhosTouchFrameRateVoteController` | Tracks touch eligibility, render demand and the deadline after release. |
| `OhosBusinessFrameRateVoteController` | Owns business handles and resolves the highest request within an instance. |
| `ComposeArkUIViewContainer` | Receives input and draw callbacks, queries the backend for pending draws and tracks host visibility. |
| `OhosLtpoFrameRateController` | Forwards the instance’s votes to ArkTS. |
| `RenderFrameManager` and `LtpoVoteManager` | Resolve the four vote sources and submit or withdraw an instance’s DisplaySync request. |

Fusion reports `invalidate()` to LTPO, sets `fusionRendererInvalid` and requests a frame. `onFrame()` consumes the flag and requests a redraw. A new invalidation during drawing sets it again. Skia reads its own pending request. Both backends check for more work in the `finally` block of `onDraw()`.

## Touch eligibility and render demand

A touch vote is eligible while at least one contact is down and for less than 100 ms after the last contact lifts. A CMP draw request during this interval enables a 120 FPS vote. A request already pending at touch-down also qualifies.

Clear the vote immediately when drawing completes without further demand. If another draw is pending, keep the vote until demand ends or the release deadline arrives. New requests do not extend the deadline. The timer runs on the UI coroutine dispatcher, so thread scheduling determines when the callback executes.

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

[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L66).

```kotlin
    fun onRenderCompleted(hasPendingRenderRequest: Boolean) {
        if (disposed || !hostActive) return
        if (!hasPendingRenderRequest || (!touchActive && nowMillis() >= eligibleUntil)) {
            clearVote()
        }
    }
```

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

Clearing the vote cancels the timer. The `generation` check rejects stale callbacks. `setVoting()` notifies ArkTS only when the state changes.

## Resolving and submitting a rate

The public API accepts integer rates from 24 to 120 inclusive. Each business handle has a token. Requesting, updating or releasing a handle recomputes the maximum business rate for its instance. An effective business rate of 72 selects 72 FPS.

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

When the resolved value becomes zero, stop an active sync with `sync.stop()`. Submit a positive rate with `setExpectedFrameRateRange()` followed by `start()`. After a stop, submit again even if the next request equals the previous rate.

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

After a failed submission the next evaluation retries the requested rate. A return to the previous rate clears the error only after the range update and DisplaySync start both succeed.

Scroll votes use physical speed. Animation votes use physical speed, normalized progress per second or an explicit rate, with the highest animation rate winning. ArkTS expires each motion source after 160 ms without an update. Completed or cancelled animations also release their individual tokens.

## Lifecycle and instance isolation

The host is active when the page and surface are marked visible and the instance is alive. Hiding closes system submission before clearing automatic votes and touch eligibility. Outstanding business handles participate again when visible. Disposal releases votes, timers, coroutines and NAPI references.

On bridge replacement, stop the old manager, replay eligible touch and business votes while the new manager is inactive, then apply host visibility. Each instance owns its state on the UI thread. Disposal detaches the business controller’s host callback and clears its requests before invoking the saved callback for the final withdrawal. A retained handle can no longer keep the host alive.

## Using and testing the implementation

A regular launch of the public test HAP runs its existing tests. Open the interactive LTPO page separately with `hdc shell aa start -b org.jetbrains.compose.testapp -a LtpoDemoAbility`.

- For application code, see the [business voting guide](ltpo-business-vote-user-manual.md).
- For all four sources, see the [framework voting rules](ltpo-framework-complete-user-manual.md).
- Kotlin tests include `OhosTouchFrameRateVoteControllerTest` and `OhosBusinessFrameRateVoteControllerTest`.
- Hypium runs `RenderFrameManager.test.ets` during the regular HAP build. To run only the ArkUI host tests, use `compose/integration-tests/ohos-test-hap/build_test_hap.sh --arkts-tests-only`.
- Build both Skia and Fusion. On a device, confirm the active backend and compare vote logs with rendering events.

# CMP LTPO 本次优化：新增票源、按需触摸票与撤票仲裁

[English](../en/ltpo-demand-optimization-user-manual.md)

## 简介

本次优化包括：**恢复业务票；触摸期间及抬手后 100ms 内有渲染请求才投 120；渲染需求结束立即清除触摸票，抬手满 100ms 时结束触摸投票资格**。Skia 和 Fusion 使用同一套投票规则。

本文只贴本次投票规则直接涉及的代码。原有滑动/动画的速度档位、续票和清理规则见[框架完整方案](ltpo-framework-complete-user-manual.md)。Demo 布局、测试全文、通用初始化和 API/ABI 过程不再展开。

源码依据：公版 develop-1.12.2-OH，起始提交 74c8bf1b7eec49693f5dd6edc2e516fe814f9814；工作分支 task/ltpo-demand-1122-20261127，包含当前 LTPO 修改。代码片段取自本工作目录。

## 约束

业务 API 接受 24～120 的整数，调用在 UI 线程执行；业务使用 `ExperimentalTencentComposeUiApi` 并从当前实例的 `LocalBusinessFrameRateVoteController.current` 获取控制器。业务 72 是当前 Demo 的请求值，接口本身不限于 72。

## 说明

阅读导航：

- [1. 本次改了哪些可投票对象](#ltpo-section-1)
- [2. 新增票源怎样计算，又怎样取消](#ltpo-section-2)
- [3. 最终票怎样决定，本次怎样真正撤票](#ltpo-section-3)

<a id="ltpo-section-1"></a>

### 1. 本次改了哪些可投票对象

| 票源 | 本次变化 | 当前计算方式 | 当前取消方式 |
| --- | --- | --- | --- |
| **业务票** | 恢复当前 CMP 实例的公开申请/更新/释放入口 | 24～120 直接指定；多个业务票取最大值；高于自动票 | release；隐藏暂停提交，恢复重投；销毁清空 |
| **触摸渲染票** | 从“触摸直接投”改为“触摸资格期内，有渲染需求才投” | 合格时固定 120；持续需求保留票 | 绘制完成且无后续需求时立即清除；抬手满 100ms、隐藏或销毁时清除 |
| **滑动票** | 沿用已有速度上报与档位 | mm/s 映射为 60/72/90/120 | 最后有效速度报告后 160ms 无更新 |
| **动画票** | 沿用已有速度计算与聚合 | 物理速度/每秒进度或显式 FPS，同实例多动画取最大值 | 结束/取消清 token；ArkTS 160ms 无更新过期 |

普通渲染请求只有在触摸资格期内才产生触摸票。业务票不要求同时有渲染需求，业务结束需要自行释放。标准 InfiniteTransition 目前没有自动独立动画票，本次也没有增加这条接入。

<a id="ltpo-section-2"></a>

### 2. 新增票源怎样计算，又怎样取消

#### 2.1 业务票：申请、更新、释放，最后取最大值

公开接口只有这几项。request 返回一张业务票；update 改这张票；release 结束这张票的需求。

源码：[BusinessFrameRateVote.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/BusinessFrameRateVote.kt#L30)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-001 -->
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

源码：[BusinessFrameRateVote.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/BusinessFrameRateVote.kt#L41)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-002 -->
```kotlin
@ExperimentalTencentComposeUiApi
interface BusinessFrameRateVote {
    /** Updates this vote to a value in the inclusive range 24..120 frames per second. */
    fun updateFrameRate(expectedFramesPerSecond: Int)

    /** Releases this vote. Repeated calls are ignored. */
    fun release()
}
```

申请时验证 24～120 范围，用新 token 保存请求值并重新计算。销毁后的实例不再建立有效票据。

源码：[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L34)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-003 -->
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

票据把更新和释放转给所属实例。释放后 owner 置空，重复释放不再影响状态；其他实例的票据不受影响。

源码：[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L87)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-004 -->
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

控制器更新或删除对应 token。删除的只是一张业务票，后续仍要计算其他业务票。

源码：[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L68)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-005 -->
```kotlin
    private fun update(token: Long, expectedFramesPerSecond: Int) {
        validateBusinessFrameRate(expectedFramesPerSecond)
        if (isDisposed || token !in votes) return
        votes[token] = expectedFramesPerSecond
        dispatchResolvedFrameRate()
    }
```

源码：[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L75)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-006 -->
```kotlin
    private fun release(token: Long) {
        if (isDisposed || votes.remove(token) == null) return
        dispatchResolvedFrameRate()
    }
```

取同实例业务票最大值；全部释放时为 0。0 是内部清业务票信号，公开参数不能用 0 替代 release。

源码：[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L80)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-007 -->
```kotlin
    private fun dispatchResolvedFrameRate(force: Boolean = false) {
        val resolvedFrameRate = if (isActive) votes.values.maxOrNull() ?: 0 else 0
        if (!force && resolvedFrameRate == lastDispatchedFrameRate) return
        frameRateSink?.invoke(resolvedFrameRate)
        lastDispatchedFrameRate = resolvedFrameRate
    }
```

隐藏时把 isActive 置为 false，向下输出 0，票据表保留；恢复输出未释放票据的最大值。业务票没有 100ms 自动到期。

源码：[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L44)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-008 -->
```kotlin
    fun setActive(active: Boolean) {
        if (isDisposed || isActive == active) return
        isActive = active
        dispatchResolvedFrameRate()
    }
```

ArkTS 接收到 0 清业务票，接收到有效正数设置业务票，随后立即重新仲裁。例：业务票 72 释放后，触摸票若仍为 120，就恢复 120；若其他票都为空才 stop。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L400)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-009 -->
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

#### 2.2 触摸渲染票：有需求投 120，需求结束立即清除

触摸票的有效区间是至少一个触点按住期间，以及最后触点抬起后不足 100ms 的时间。区间内收到 CMP 渲染请求时申请 120，当前绘制处理完且没有后续需求时立即清除。按住期间没有无请求延迟计时；`TOUCH_UP_WINDOW_MILLIS=100` 只表示抬手后的投票资格长度。

- `touchActive`：是否至少还有一个触点按住。
- `eligibleUntil`：最后触点抬起后 100ms 的截止时间。
- `voting`：当前是否持有触摸票。状态不变时不重复通知。
- `cancelTimer`：用于取消抬手后的窗口计时；按住期间不创建计时任务。

按下时会计入已经排队的渲染需求。最后触点抬起时设置窗口截止时间；已有触摸票仍随需求状态变化。

源码：[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L41)。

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

收到请求时检查触摸资格。按住期间保持有效票；抬手后申请的票受固定窗口截止时间限制。

源码：[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L55)。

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

绘制完成后，若没有后续需求，立即清除触摸票；若仍有下一帧需求，则保留票，直到需求结束或抬手窗口结束。

源码：[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L66)。

```kotlin
    fun onRenderCompleted(hasPendingRenderRequest: Boolean) {
        if (disposed || !hostActive) return
        if (!hasPendingRenderRequest || (!touchActive && nowMillis() >= eligibleUntil)) {
            clearVote()
        }
    }
```

抬手满 100ms 后关闭触摸投票资格。这个计时任务不会被后续渲染请求延长。

源码：[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L94)。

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

清除票时取消窗口计时，`generation` 隔离已经取消的回调。变化通过 `onVoteChanged(false)` 通知 ArkTS，随后重新计算业务票、滑动票和动画票。

源码：[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L111)。

```kotlin
    private fun clearVote() {
        cancelExpiry()
        setVoting(false)
    }
```

源码：[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L116)。

```kotlin
    private fun cancelExpiry() {
        generation++
        cancelTimer?.invoke()
        cancelTimer = null
    }
```

源码：[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L122)。

```kotlin
    private fun setVoting(active: Boolean) {
        if (voting == active) return
        voting = active
        onVoteChanged(active)
    }
```

| 事件 | 结果 |
| --- | --- |
| 按住时第 0ms 请求，第 16ms 绘制结束，没有后续需求 | 第 16ms 立即清除触摸票 |
| 按住时持续动画，每帧结束仍有下一帧需求 | 保留触摸票，票值不变时不重复提交 |
| 抬手后第 30ms 请求，第 40ms 绘制结束，没有后续需求 | 抬手后第 40ms 立即清除触摸票 |
| 抬手后第 90ms 请求，第 100ms 仍有绘制需求 | 第 100ms 结束触摸票，绘制继续 |

触摸 120 票有效时会覆盖较低的滑动票、动画票；清除触摸票后立即采用剩余票决策。业务票继续保持最高优先级。

#### 2.3 Skia 和 Fusion 从哪里报告渲染需求

Skia 的 invalidate 经现有分发器进入下面的基类方法；同步刷新 requestSyncRefresh 也调用同一 onRenderRequest 钩子。Fusion 在合并重复 invalidate 之前通知，保证请求合并时仍能通知触摸投票控制器。

源码：[ArkUIViewController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/arkui/ArkUIViewController.kt#L941)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-014 -->
```kotlin
    override fun invalidate() {
        onRenderRequest()
        invalid = true
        frameController?.requireFrameCallback("invalidate")
    }
```

源码：[FusionRendererStrategyImpl.kt](../../compose/ui/ui/src/ohosMain/fusionRenderer/kotlin/androidx/compose/ui/platform/FusionRendererStrategyImpl.kt#L245)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-015 -->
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

容器把渲染请求交给触摸投票控制器。VSync 回调本身不作为触摸投票需求。

源码：[ComposeArkUIViewContainer.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/window/ComposeArkUIViewContainer.kt#L268)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-016 -->
```kotlin
    internal override fun onRenderRequest() {
        touchFrameRateVoteController.onRenderRequest()
    }
```

Skia 和 Fusion 均通过容器 `onDraw()` 的 `finally` 通知绘制完成。后续渲染需求由当前后端的待绘制标记判断：Fusion 使用 `fusionRendererInvalid`，Skia 使用 `hasPendingRenderRequest()`。动画等待下一帧、快照变化等需要继续绘制的状态，通过场景的 `updateInvalidations()` 调用后端 `invalidate()`，设置这些标记。场景中的普通协程任务不保留触摸票。外部原生 Surface 独立绘制不会自动设置这些 CMP 标记。

源码：[ComposeArkUIViewContainer.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/window/ComposeArkUIViewContainer.kt#L272)。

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

源码：[ComposeArkUIViewContainer.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/window/ComposeArkUIViewContainer.kt#L1116)。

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

#### 2.4 隐藏时立即取消资格，避免旧票带到恢复后

页面或 Surface 隐藏后，先关闭 ArkTS 提交，再清触摸状态和暂停业务输出。顺序可以避免“先清业务 72，短暂露出自动 120，再停止”的中间提交。

源码：[ComposeArkUIViewContainer.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/window/ComposeArkUIViewContainer.kt#L290)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-017 -->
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

触摸控制器清理资格与计时，并增加 generation；恢复后旧回调不能清掉新票。业务控制器仍保存未释放的业务请求。

源码：[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L73)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-018 -->
```kotlin
    fun setHostActive(active: Boolean) {
        if (disposed || hostActive == active) return
        hostActive = active
        if (!active) clear()
    }
```

源码：[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L105)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-019 -->
```kotlin
    private fun clear() {
        touchActive = false
        eligibleUntil = Long.MIN_VALUE
        clearVote()
    }
```

源码：[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L111)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-020 -->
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

### 3. 最终票怎样决定，本次怎样真正撤票

#### 3.1 先业务，再自动票最大值

本次默认规则为：业务票非零就采用业务值；没有业务票时，取触摸、滑动、动画的最大值。业务 72 与触摸 120 共存时，最终为 **72**，不是四种票一起取最大值。

下列完整函数按业务票优先、框架票取最大值的顺序计算结果。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L92)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-021 -->
```typescript
  resolveExpectedFrameRate(): number {
    if (this.businessFrameRate > 0) {
      return this.businessFrameRate
    }
    return Math.max(this.touchVote ? LtpoVoteManager.TOUCH_FPS : 0,
      this.translateFrameRate, this.animateFrameRate)
  }
```

#### 3.2 清触摸票后重新计算剩余票

Kotlin 的 onVoteChanged 最终调用下面的 ArkTS 方法。false 只清触摸票，再调用统一提交函数检查剩余票源。不会把业务、滑动或动画票一并清掉。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L331)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-022 -->
```typescript
  voteTouchFrameRate(active: boolean) {
    if (this.isDisposed) return
    this.ltpoVoteManager.setTouchVote(active)
    this.applyFrameRateRangeIfNeeded()
  }
```

#### 3.3 无有效票时明确调用 stop

下面的函数是本次撤票改动的核心：

1. 宿主隐藏，或者所有票为 0：当前已启动才调用 `sync.stop()`。
2. 仍有票、DisplaySync 正在运行、最近一次提交成功且票值相同，跳过重复提交。
3. 仍有票且票值变化、之前已停止或提交失败，重新提交期望范围。

判断重复提交时同时检查 isSyncStart，因此 120→stop→120 可以再次正常启动。触摸票过期后还有动画 60，则更新成 60；业务 72 有效时则继续保持 72。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L464)。

<!-- source-excerpt: ltpo-demand-optimization-user-manual.md-023 -->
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

正数票由 `applyFrameRateRange()` 调用 `sync.setExpectedFrameRateRange(range)` 和 `sync.start()`；其完整函数已放在[框架方案第 3 节](ltpo-framework-complete-user-manual.md#ltpo-section-3)。两后端共用此管理器。stop 只撤该实例的系统票，不主动停止 CMP 的正常绘制。

## 注意事项

- 本次改变业务票、触摸票和无票处理；原有滑动/动画的速度档位及 160ms 过期继续使用。
- 100ms 是抬手后触摸投票资格的逻辑期限；实际回调受 UI 线程调度影响。业务票优先意味着低于自动票的业务 72 也会覆盖自动 120。

## 常见问题及处理

| 问题 | 处理规则 |
| --- | --- |
| 没有渲染请求，还会新投触摸 120 吗？ | 不会；但原本已有的业务、滑动或动画票可以继续有效 |
| 100ms 后一定 stop 吗？ | 先清触摸票；业务和其他自动票也为空时才 stop |
| 业务 72 释放后一定无票吗？ | 看其他票源；还有自动票就恢复其最大值 |
| 无限动画一直运行，为何顶部可以无票？ | 标准 InfiniteTransition 未自动上报独立动画票；当前没有补这一接入 |

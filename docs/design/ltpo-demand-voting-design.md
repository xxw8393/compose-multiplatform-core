# LTPO 按需触摸投票实现说明

[English](../en/ltpo-demand-voting-design.md)

OHOS LTPO 按 CMP 实例维护业务票、触摸票、滑动票和动画票。业务票优先；没有业务票时，采用三类框架票的最大值。宿主隐藏或无有效票时，停止该实例的系统投票。Skia 和 Fusion 使用同一套规则。

## 模块职责与调用顺序

| 模块 | 职责 |
| --- | --- |
| `OhosTouchFrameRateVoteController` | 保存触摸状态、渲染需求对应的触摸票及抬手截止时间 |
| `OhosBusinessFrameRateVoteController` | 管理业务票据，计算同实例业务票最大值 |
| `ComposeArkUIViewContainer` | 接收触摸与渲染回调，读取后端待绘制状态，管理宿主可见性 |
| `OhosLtpoFrameRateController` | 将实例票值传递给 ArkTS |
| `RenderFrameManager` / `LtpoVoteManager` | 汇总四类票值，调用 DisplaySync 提交或撤销系统投票 |

Fusion 的 `invalidate()` 通知 LTPO 有渲染请求，并设置 `fusionRendererInvalid`、申请帧回调。`onFrame()` 处理请求时清除该标志并通知重绘；本次绘制中产生的新请求会再次设置该标志。Skia 使用自己的待渲染请求状态。两后端均在 `onDraw()` 的 `finally` 中检查后续需求。

## 触摸投票资格与渲染需求

至少一个触点按住期间，以及最后一个触点抬起后不足 100ms，具有触摸投票资格。资格期内收到 CMP 渲染请求，申请 120 触摸票。按下时已经排队的请求也参与判断。

本次绘制处理结束且没有后续需求时，立即清除触摸票。仍有下一帧需求时保留票，直到需求结束或抬手后的 100ms 资格期限结束。后续请求不会延长抬手截止时间。计时任务使用 UI 协程，实际执行时间受 UI 线程调度影响。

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

源码：[OhosTouchFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosTouchFrameRateVoteController.kt#L66)。

```kotlin
    fun onRenderCompleted(hasPendingRenderRequest: Boolean) {
        if (disposed || !hostActive) return
        if (!hasPendingRenderRequest || (!touchActive && nowMillis() >= eligibleUntil)) {
            clearVote()
        }
    }
```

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

清除触摸票时取消计时任务，并通过 `generation` 使已经取消的回调失效。`setVoting()` 只在状态变化时通知 ArkTS。

## 票值计算与系统提交

业务 API 接受 24～120 的整数。每张业务票对应一个 token；申请、更新和释放后重新计算同实例最大值。业务 72 有效时，最终采用 72。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L92)。

```typescript
  resolveExpectedFrameRate(): number {
    if (this.businessFrameRate > 0) {
      return this.businessFrameRate
    }
    return Math.max(this.touchVote ? LtpoVoteManager.TOUCH_FPS : 0,
      this.translateFrameRate, this.animateFrameRate)
  }
```

最终结果为 0 时调用 `sync.stop()`。正数结果在需要更新时通过 `setExpectedFrameRateRange()` 和 `start()` 提交。停止后再次收到相同票值，也会重新提交。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L464)。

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

系统提交失败后，下一次仲裁会重新提交期望值。即使恢复到上一次成功的帧率，也要等帧率区间设置和 DisplaySync 启动都成功才恢复正常状态。

滑动票按物理速度选择档位；动画票按物理速度、每秒进度或显式 FPS 计算，同实例多个动画取最大值。滑动与动画在 ArkTS 侧均有 160ms 无更新过期处理；动画结束或取消时也会主动清理对应票据。

## 生命周期与实例隔离

容器有效条件为页面可见、Surface 可见且实例未销毁。隐藏时先停止系统提交，再清理触摸状态和框架自动票；业务票据保留，恢复可见后重新参与计算。销毁时清理业务票据、计时任务、协程和 NAPI 引用。

替换桥接对象时，先停止旧管理器，再在新管理器暂停提交期间重放仍有效的业务票和触摸票，最后根据宿主可见性恢复提交。各实例分别保存投票状态，所有操作在 UI 线程执行。实例销毁时，业务控制器先移除宿主回调引用并清空票据，再通过局部保存的回调完成最后一次撤票。外部保留旧句柄不会延长宿主生命周期。

## 接入与验证入口

安装公共测试 HAP 后，普通启动执行原有自测。单独打开 LTPO 交互演示可执行 `hdc shell aa start -b org.jetbrains.compose.testapp -a LtpoDemoAbility`。

- 业务接口和使用示例：[业务投票手册](../guides/ltpo-business-vote-user-manual.md)。
- 四类票的完整规则：[框架方案](../guides/ltpo-framework-complete-user-manual.md)。
- Kotlin 测试：`OhosTouchFrameRateVoteControllerTest`、`OhosBusinessFrameRateVoteControllerTest`。
- ArkTS 主机测试使用 Hypium 执行 `RenderFrameManager.test.ets`。运行 `compose/integration-tests/ohos-test-hap/build_test_hap.sh --arkts-tests-only` 可单独执行，常规 HAP 构建也会运行。
- 后端验证分别检查 Skia 和 Fusion 的编译结果；设备验证结合实际运行后端、投票日志和跟踪文件。

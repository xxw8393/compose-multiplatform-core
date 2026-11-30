# CMP LTPO：票源、计算与取消、最终仲裁

[English](../en/ltpo-framework-complete-user-manual.md)

## 简介

当前 LTPO 由四类票源组成：**业务票、触摸渲染票、滑动票、动画票**。同一 CMP 实例中，业务票优先；没有业务票时，三类自动票取最大值；没有有效票或宿主隐藏时，停止该实例的系统投票。

本文只围绕三个问题说明当前方案：谁能投票、每类票如何算和取消、最终如何决定。代码只贴直接参与这些规则的函数，不再展开整文件、Demo 页面、测试文件和通用桥接。新增改动另见[本次优化说明](ltpo-demand-optimization-user-manual.md)。

源码依据：公版 develop-1.12.2-OH，起始提交 74c8bf1b7eec49693f5dd6edc2e516fe814f9814；工作分支 task/ltpo-demand-1122-20261127，包含当前 LTPO 修改。代码片段取自本工作目录。

## 约束

当前方案适用于 Skia 和 Fusion。票值是 CMP 提交的期望 FPS，内部 0 表示无票；屏幕实际刷新率由系统决定。控制状态按 CMP 实例保存，操作在 UI 线程执行。

## 说明

阅读导航：

- [1. 哪些东西可以投票](#ltpo-section-1)
- [2. 每类票怎样计算，又怎样取消](#ltpo-section-2)
- [3. 最终的票怎样决定](#ltpo-section-3)

<a id="ltpo-section-1"></a>

### 1. 哪些东西可以投票

| 票源 | 什么行为产生它 | 票值怎样得到 | 怎样取消 |
| --- | --- | --- | --- |
| **业务票** | 开发者调用 `requestFrameRate()` | 直接指定 24～120；同实例多张业务票取最大值 | 业务 `release()`；隐藏暂停提交，恢复可重投；销毁清空 |
| **触摸渲染票** | 有触点按住或抬手不足 100ms 时，发生渲染请求 | 固定为 120 | 绘制完成且无后续需求时立即清除；抬手满 100ms、隐藏或销毁时清除 |
| **滑动票** | 惯性滚动、程序化滚动等已接入路径上报速度 | 按毫米/秒映射到 60、72、90、120 | 最后一次有效速度上报后 160ms 无更新；隐藏清理 |
| **动画票** | 已接入的 Animatable、animate*AsState、Transition 等，或显式动画上报接口 | 根据物理速度、每秒进度或显式 FPS；同实例多动画取最大值 | 动画结束/取消清对应 token；ArkTS 另有 160ms 无更新过期 |

触摸本身只是让后续渲染请求具备投票资格。普通渲染请求如果不在触摸资格期内，不会单独产生一张触摸票。拖动列表时，触摸票和运动票可以同时存在。

**当前标准 InfiniteTransition 没有自动上报独立动画票。** 已有 `isInfinite=true` 的 60 上限仅作用于显式带这个标记上报的动画票；Demo 紫色圆环在触摸票到期后仍可继续旋转并显示无票。

<a id="ltpo-section-2"></a>

### 2. 每类票怎样计算，又怎样取消

#### 2.1 业务票：直接取业务请求值，多张取最大值

业务从 `LocalBusinessFrameRateVoteController.current` 获取当前实例控制器，调用 `requestFrameRate(72)` 得到票据。票据 `updateFrameRate()` 改请求值，`release()` 结束该业务需求。输入必须是 24～120 的整数；公开接口用 release 释放，不能传 0 代替。

源码：[BusinessFrameRateVote.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/BusinessFrameRateVote.kt#L77)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-001 -->
```kotlin
internal fun validateBusinessFrameRate(expectedFramesPerSecond: Int) {
    require(expectedFramesPerSecond in 24..120) {
        "Business frame rate must be in the inclusive range 24..120: " + expectedFramesPerSecond
    }
}
```

申请时把业务给出的 FPS 保存到这张票的 token，再计算所有业务票的结果。

源码：[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L34)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-002 -->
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

控制器把每张业务票存入 `votes[token]`，最终输出其中最大值。宿主隐藏时输出 0，但保留票据；相同聚合结果不重复下发。这里计算的是业务票内部结果，稍后才与自动票仲裁。

源码：[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L80)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-003 -->
```kotlin
    private fun dispatchResolvedFrameRate(force: Boolean = false) {
        val resolvedFrameRate = if (isActive) votes.values.maxOrNull() ?: 0 else 0
        if (!force && resolvedFrameRate == lastDispatchedFrameRate) return
        frameRateSink?.invoke(resolvedFrameRate)
        lastDispatchedFrameRate = resolvedFrameRate
    }
```

释放对应 token 后重新计算；还有别的业务票就继续使用剩余最大值，全部释放才输出 0。业务票没有 100ms 或 160ms 自动过期。

源码：[OhosBusinessFrameRateVoteController.kt](../../compose/ui/ui/src/ohosMain/kotlin/androidx/compose/ui/platform/OhosBusinessFrameRateVoteController.kt#L75)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-004 -->
```kotlin
    private fun release(token: Long) {
        if (isDisposed || votes.remove(token) == null) return
        dispatchResolvedFrameRate()
    }
```

例子：业务 A=72、业务 B=90 → 业务结果 90；释放 B → 业务结果 72；释放 A → 业务结果 0。业务结果大于 0 时，即使触摸票为 120，最终也采用该业务结果。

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

绘制完成后，若没有后续需求，立即清除触摸票；若仍有下一帧需求，则保留票，直到需求结束或抬手窗口结束。 后续需求使用当前后端的待绘制标记；动画等待下一帧等状态通过场景失效通知生成后端请求。场景中的普通协程任务不保留触摸票。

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

#### 2.3 滑动票：速度换算成毫米/秒，再查档位

默认惯性滚动、animateScrollBy、Lazy 列表/Pager 定位动画、Snap 滚动等路径上报速度。公共接口过滤非有限值、取绝对值，零速度不提交新票。密度优先使用有效显式值或实例密度；无有效值时默认 2.76。有效密度为正时，换算如下：

`毫米/秒 = 像素/秒 ÷ (densityScale × 160) × 25.4`

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L135)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-010 -->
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

| 毫米速度 v（mm/s） | 滑动票 FPS |
| --- | ---: |
| 0 < v ≤ 10 | 60 |
| 10 < v ≤ 46 | 72 |
| 46 < v ≤ 77 | 90 |
| 77 < v ≤ 800 | 120 |
| v > 800 | 90 |

超过 800 后回到 90 是当前实现中的明确规则。下面完整函数展示档位边界。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L112)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-011 -->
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

每次收到有效正数速度票后，都调用下面的过期函数，先取消上次计时再安排新的 160ms 计时。停稳后零速度不会直接清票，因此依赖最后有效报告后的 160ms 过期；到期把 translateFrameRate 清成 0，再仲裁。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L554)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-012 -->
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

#### 2.4 动画票：按动画速度计算，按 token 聚合

已接入的动画逐帧调用 `reportLtpoAnimationVelocity`：Offset、Size、IntOffset、IntSize、Rect 使用速度向量的长度作为像素/秒；其他类型使用“速度向量长度 ÷ 起止值向量距离”，得到每秒进度。向量长度按各维平方和开根号计算。

Demo 绿色小球使用 Float 从 0 到 1 的 Animatable，因此走每秒进度路径。动画整体持续 2 秒，也会因缓动曲线而在不同时间得到不同速度票。

源码：[LtpoAnimationTracking.kt](../../compose/animation/animation-core/src/commonMain/kotlin/androidx/compose/animation/core/LtpoAnimationTracking.kt#L28)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-013 -->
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

物理速度先按前述密度公式转换，档位与滑动一致。归一化速度使用另一张表：每秒进度不超过 0.8 → 60；大于 0.8 且不超过 2.5 → 72；大于 2.5 → 90。显式 `reportLtpoAnimationFrameRate` 则直接提供 FPS，随后统一校验和聚合。

源码：[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L192)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-014 -->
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

正数动画票限制在 24～120。显式 `isInfinite=true` 时，先把这一张票限制到 60；这不会限制业务票或其他自动票。0/负数代表清掉对应动画票。

源码：[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L166)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-015 -->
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

通过校验后按 token 保存；结果为 0 时清对应 token。每次更新都重新计算实例内的动画票。

源码：[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L46)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-016 -->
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

每个动画 token 保存自己的票，同一实例内取最大 FPS。`rateType.priority` 只在 FPS 相同的情况下做次级比较，不会让较低 FPS 的 Physical 票压过较高 FPS 的其他票。

源码：[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L131)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-017 -->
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

变化立即下发；相同 FPS 连续上报时，距离上次下发满 80ms 才续报。这里没有独立后台定时器，仍需要新的动画上报触发。

源码：[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L142)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-018 -->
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

动画取消分两层：

1. **Kotlin 清具体动画 token**：Animatable 正常完成/取消会进入 endAnimation，Transition 完成/移除也有清票；清掉一个 token 后，重新计算剩余动画票，最后一个清掉才报告 0。
2. **ArkTS 清聚合后的动画票**：收到 0 立即清；收到正数重置 160ms 过期计时，无更新则超时清票。该计时清的是 ArkTS 动画票，不会自动删除 Kotlin token 表里的每一项。

源码：[Animatable.kt](../../compose/animation/animation-core/src/commonMain/kotlin/androidx/compose/animation/core/Animatable.kt#L361)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-019 -->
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

源码：[OhosLtpoAnimationAggregator.kt](../../compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/platform/OhosLtpoAnimationAggregator.kt#L117)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-020 -->
```kotlin
    fun clearFrameRate(token: Any) {
        if (activeVotes.remove(token) != null) {
            reportAggregatedFrameRate("clear")
        }
    }
```

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L418)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-021 -->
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

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L573)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-022 -->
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

### 3. 最终的票怎样决定

#### 3.1 先计算每类票，再做实例级仲裁

令 B 为同实例业务票最大值，T 为触摸票（0 或 120），S 为滑动票，A 为动画票最大值。当前默认规则：

- 宿主隐藏：停止本实例系统投票。
- 宿主可见且 B > 0：**最终值 = B**。
- 宿主可见且 B = 0：**最终值 = max(T, S, A)**。
- 最终值为 0：停止本实例系统投票，让系统决定此时的帧率。

下列函数先检查业务票，再计算三类框架票的最大值。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L92)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-023 -->
```typescript
  resolveExpectedFrameRate(): number {
    if (this.businessFrameRate > 0) {
      return this.businessFrameRate
    }
    return Math.max(this.touchVote ? LtpoVoteManager.TOUCH_FPS : 0,
      this.translateFrameRate, this.animateFrameRate)
  }
```

| 业务 B | 触摸 T | 滑动 S | 动画 A | 最终结果 |
| ---: | ---: | ---: | ---: | --- |
| 72 | 120 | 90 | 60 | **72，业务优先** |
| 0 | 120 | 90 | 60 | 120 |
| 0 | 0 | 90 | 60 | 90 |
| 0 | 0 | 0 | 60 | 60 |
| 0 | 0 | 0 | 0 | 无票，stop |

释放业务 72 后，如果触摸 120 还有效，就切成 120；如果触摸到期但动画 60 还有效，就切成 60。清某一类票只影响这一类，最终结果由剩余票重新决定。

#### 3.2 怎样把结果提交或取消

`applyFrameRateRangeIfNeeded()` 负责三个动作：无票/隐藏时 stop；DisplaySync 正在运行、最近一次提交成功且票值相同时跳过重复提交；有票且需要更新时提交 `{ expected, min: 0, max: 120 }`。停止后再次收到相同的 120，由于 isSyncStart 已为 false，仍会重新提交。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L464)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-024 -->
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

正数票最终通过以下函数调用 DisplaySync。只有 setExpectedFrameRateRange 和 start 成功后，才记录本次已提交值；申请异常记录 error，后续入口触发时可以再尝试。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L502)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-025 -->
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

#### 3.3 页面隐藏时，所有票怎样处理

容器有效条件为“页面可见且 Surface 可见且实例未销毁”。隐藏时先关闭系统提交，再清触摸状态和暂停业务输出；ArkTS 同时清掉自动票及其过期计时。业务票据保留，恢复后可再次投票；实例销毁才清空票据。

源码：[RenderFrameManager.ets](../../compose/ui/ui-arkui/src/ohosArm64Main/cpp/compose/src/main/ets/compose/RenderFrameManager.ets#L319)。

<!-- source-excerpt: ltpo-framework-complete-user-manual.md-026 -->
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

## 注意事项

- 清掉触摸票、滑动票或动画票后，都要重新仲裁；只有没有其他有效票时才 stop。业务票没有自动过期，使用结束应 release。
- 同实例的业务票优先级最高；自动票彼此取最大值。各实例分别提交后，屏幕最终刷新率还由系统统一决定。
- 标准 InfiniteTransition 自动动画票仍是接入缺口；目前不能把它概括为“无限动画自动投 60”。

## 常见问题及处理

| 问题 | 结论 |
| --- | --- |
| 手仍按着为什么清触摸票？ | 当前绘制完成且没有后续需求时立即清除；手指按住本身不保留票 |
| 动画没停但显示无票？ | 标准 InfiniteTransition 当前没有独立动画上报；撤票不停止正常绘制 |

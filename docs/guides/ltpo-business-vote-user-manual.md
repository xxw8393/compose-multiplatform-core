# CMP 实例业务帧率投票接入指南

[English](../en/ltpo-business-vote-user-manual.md)

业务可以为当前 CMP 实例申请一个帧率票。业务票高于框架的触摸、滚动和动画票，例如业务申请 60 时，框架的触摸 120 不会覆盖它。该能力覆盖 OHOS 的 Skia 和 Fusion 两种后端。

票是提交给系统的刷新率期望。系统还会考虑其他实例、窗口、应用和设备策略；申请 60 不等于保证屏幕始终以 60 Hz 刷新。接口本身不产生绘制请求。

## 在页面进入时申请，离开时释放

在共享 Kotlin 业务代码中使用下面的接口。接口目前带有 `ExperimentalTencentComposeUiApi` 标记。

```kotlin
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.ExperimentalTencentComposeUiApi
import androidx.compose.ui.LocalBusinessFrameRateVoteController

@OptIn(ExperimentalTencentComposeUiApi::class)
@Composable
fun BusinessPage() {
    val controller = LocalBusinessFrameRateVoteController.current
    DisposableEffect(controller) {
        val vote = controller.requestFrameRate(60)
        onDispose { vote.release() }
    }
    // 页面内容。
}
```

`LocalBusinessFrameRateVoteController` 由所在 `ComposeArkUIViewContainer` 提供。应从需要控制的 CMP 实例内部取得，按实例管理；不要保存为全局单例。申请票应放在业务事件或 Compose 副作用中，避免在可重组函数的正文中直接申请。

## 调整和释放已有票

```kotlin
val vote = controller.requestFrameRate(60)
// 同一个业务场景调整期望时，更新原句柄。
vote.updateFrameRate(90)
// 业务场景结束时释放。重复释放安全。
vote.release()
```

以上调用都在 UI 线程执行。`requestFrameRate` 和 `updateFrameRate` 只接受 24～120 的整数，越界会抛出 `IllegalArgumentException`。需要退出时调用 `release()`，不要用 `0` 代替。

每次申请返回独立句柄。同一实例有多张业务票时，选择其中最大值；释放一个句柄只移除这一张票。例：申请 60 和 90 → 生效 90；释放 90 → 恢复 60；再释放 60 → 重新评估框架当前有效的自动票，无票时退出系统投票。

## 生命周期

| 事件 | 行为 |
| --- | --- |
| 页面或 Surface 隐藏 | 立即退出实例的有效投票；保留未释放的业务句柄和期望值 |
| 隐藏期间更新业务句柄 | 更新保存值，暂不向系统提交 |
| 页面和 Surface 重新可见 | 恢复仍有效的业务票 |
| 实例销毁 | 撤票、清空句柄；旧句柄后续更新和释放不再改变投票 |
| 桥接对象晚绑定或替换 | 重放仍有效的业务票和未过期的触摸票 |

业务票不受抬手后 100ms 触摸资格期限控制。业务必须配对释放；页面隐藏暂停投票不代替业务结束时释放句柄。

不提供 OHOS LTPO 桥接的平台使用默认空实现：仍校验参数，但不向系统投票。因此共享业务代码可以编译到其他平台。

## 自动触摸投票与业务票的关系

- 手指在屏幕上，或最后一根手指抬起后不足 100ms，构成触摸投票的资格窗口。
- 窗口内收到渲染请求才建立触摸 120 票。静态触摸不产生票。
- 本次绘制完成且没有后续渲染请求时，立即清除触摸票；仍有后续需求时，在资格窗口内保留触摸票。
- 最后一个触点抬起后满 100ms，结束触摸投票资格并清除触摸票。后续渲染请求不会延长这个期限。
- 撤销触摸票后重新选择业务、滚动、动画等有效票。所有票均为空时调用当前实例的 `DisplaySync.stop()`，交给系统决定此时帧率。

## 调试

Kotlin 诊断使用现有 `androidx.ohosLtpoDiagnostics=true` 和 `androidx.kLogLevel=DEBUG` 配置。ArkTS 诊断由 `LtpoDiagnosticsConfig.ets` 控制；诊断关闭时，不增加逐帧日志。

排查时同时看实例、后端、渲染请求与投票日志。只看屏幕刷新率，无法区分当前 CMP 的票与其他系统投票。

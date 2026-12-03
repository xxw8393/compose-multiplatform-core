/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
import { LtpoVoteStatus, RenderFrameManager } from '@cpf-kmp-cmp/compose'
import { hilog } from '@kit.PerformanceAnalysisKit'

// Keep status rendering outside Compose: observing a vote must not renew the touch vote.
@Component
export struct LtpoVoteStatusPanel {
  @Prop @Watch('connectObserver') controllerId: string = ''
  @Prop backend: string = ''
  @State private status: LtpoVoteStatus = new LtpoVoteStatus()
  private unsubscribe: (() => void) | undefined = undefined

  aboutToAppear() { this.connectObserver() }

  aboutToDisappear() {
    this.unsubscribe?.()
    this.unsubscribe = undefined
  }

  private connectObserver() {
    this.unsubscribe?.()
    this.status = new LtpoVoteStatus()
    this.unsubscribe = RenderFrameManager.observeVotes(this.controllerId, (status: LtpoVoteStatus) => {
      this.status = status
      hilog.info(0x0001, 'LTPO_DEMO',
        'instance=%{public}s current=%{public}d state=%{public}s last=%{public}d withdrawals=%{public}d source=%{public}s',
        this.controllerId, status.currentFrameRate, status.state, status.lastFrameRate,
        status.withdrawalCount, status.source)
    })
  }

  private stateLabel(): string {
    switch (this.status.state) {
      case 'voting': return '投票中'
      case 'withdrawn': return '已撤票 · 系统决定帧率'
      case 'idle': return '尚未投票'
      case 'disposed': return '实例已退出'
      case 'error': return '投票提交失败'
      default: return '等待实例连接'
    }
  }

  private sourceLabel(): string {
    switch (this.status.source) {
      case 'touch': return '触摸渲染'
      case 'business': return '业务'
      case 'motion': return '滚动或动画'
      case 'framework': return '框架自动策略'
      default: return '—'
    }
  }

  build() {
    Column({ space: 7 }) {
      Row() {
        Text('LTPO 投票测试').fontSize(20).fontWeight(FontWeight.Bold)
        Blank()
        Text(this.backend === 'skia' ? 'Skia' : '统一渲染 · Fusion').fontSize(12).fontColor('#536078')
      }.width('100%')
      Row({ space: 12 }) {
        Text(this.status.state === 'waiting' ? '—' :
          this.status.currentFrameRate > 0 ? `${this.status.currentFrameRate} FPS` : '无投票')
          .id('ltpo-current-vote')
          .fontSize(32).fontWeight(FontWeight.Bold).fontColor('#172B4D')
        Text(this.stateLabel()).id('ltpo-vote-state').fontSize(14)
          .fontColor(this.status.state === 'error' ? '#B3261E' : '#176B3A')
      }.width('100%')
      Text(this.status.lastFrameRate > 0 ?
        `上次投票：${this.status.lastFrameRate} FPS · ${this.sourceLabel()}    已撤票：${this.status.withdrawalCount} 次` :
        '尚无投票记录；请触摸下方区域')
        .id('ltpo-vote-history').width('100%').fontSize(13).fontColor('#40516B')
      Text('显示当前 CMP 实例的投票期望，不是屏幕实测帧率。')
        .width('100%').fontSize(12).fontColor('#65738A')
      Text('绿色播 2 秒；紫色启停无限动画；列表上下滑；蓝色业务 72，橙色释放。')
        .width('100%').fontSize(12).fontColor('#40516B')
    }
    .width('100%').height(210)
    .alignItems(HorizontalAlign.Start)
    .padding({ left: 18, right: 18, top: 14, bottom: 12 })
    .backgroundColor('#F4F7FC')
  }
}

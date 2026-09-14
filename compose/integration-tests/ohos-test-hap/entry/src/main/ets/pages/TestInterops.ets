/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

import { registerComposeInteropBuilder } from '@cpf-kmp-cmp/compose/src/main/ets/compose/ArkUIView'
import { recordInAppTestResult } from 'libentry.so'

interface TestLabelArgs {}

@Builder
function ohosTestLabelBuilder(args: TestLabelArgs) {
  OhosTestProbe({
    caseId: 'arkui.label.medium',
    title: 'ArkUI View',
    subtitle: 'interop',
    probeBackgroundColor: '#2E7D32',
    subtitleColor: '#E7F5EA',
    minWidth: 120,
    minHeight: 64
  })
}

@Builder
function ohosTestWideLabelBuilder(args: TestLabelArgs) {
  OhosTestProbe({
    caseId: 'arkui.label.wide',
    title: 'Wide Label',
    subtitle: 'registry driven',
    probeBackgroundColor: '#0B6B8A',
    subtitleColor: '#E6F4F8',
    minWidth: 160,
    minHeight: 64
  })
}

@Builder
function ohosTestTouchTargetBuilder(args: TestLabelArgs) {
  OhosTestProbe({
    caseId: 'arkui.touch.target',
    title: 'Touch Target',
    subtitle: 'center anchor',
    probeBackgroundColor: '#8A5A00',
    subtitleColor: '#FFF4DA',
    inputRequired: true,
    minWidth: 160,
    minHeight: 96
  })
}

@Component
struct OhosTestProbe {
  caseId: string = ''
  title: string = ''
  subtitle: string = ''
  probeBackgroundColor: string = '#2E7D32'
  subtitleColor: string = '#E7F5EA'
  inputRequired: boolean = false
  minWidth: number = 1
  minHeight: number = 1
  @State clickCount: number = 0

  aboutToDisappear() {
    recordInAppTestResult(this.marker('arkts_aboutToDisappear_event'), true)
  }

  private marker(name: string): string {
    return `rendering.visual_case.${this.caseId}.${name}`
  }

  private probeId(): string {
    return `visual-golden-probe-${this.caseId}`
  }

  private numberValue(value: string | number): number {
    if (typeof value === 'number') {
      return value
    }
    const parsed = Number(value)
    if (Number.isNaN(parsed)) {
      return 0
    }
    return parsed
  }

  build() {
    Column() {
      Text(this.title)
        .fontSize(14)
        .fontColor(Color.White)
        .fontWeight(FontWeight.Medium)
      Text(this.subtitle)
        .fontSize(10)
        .fontColor(this.subtitleColor)
      if (this.inputRequired) {
        Text(this.clickCount > 0 ? `Clicked ${this.clickCount}` : 'Waiting tap')
          .fontSize(10)
          .fontColor('#FFFFFF')
      }
    }
      .justifyContent(FlexAlign.Center)
      .alignItems(HorizontalAlign.Center)
      .width('100%')
      .height('100%')
      .id(this.probeId())
      .backgroundColor(this.probeBackgroundColor)
      .onClick(() => {
        this.clickCount++
        if (this.inputRequired) {
          recordInAppTestResult(this.marker('arkts_click_event'), this.clickCount > 0)
        }
      })
      .onAppear(() => {
        recordInAppTestResult(this.marker('arkts_onAppear_event'), true)
      })
      .onAreaChange((oldValue: Area, newValue: Area) => {
        const width = this.numberValue(newValue.width as string | number)
        const height = this.numberValue(newValue.height as string | number)
        const boundsValid = width >= this.minWidth && height >= this.minHeight
        const visibleAreaValid = width > 0 && height > 0
        recordInAppTestResult(this.marker('arkts_onAreaChange_event'), true)
        recordInAppTestResult(this.marker('arkts_visual_bounds_valid'), boundsValid)
        recordInAppTestResult(this.marker('arkts_visual_visible_area'), visibleAreaValid)
      })
  }
}

export function registerOhosTestInteropBuilders() {
  registerComposeInteropBuilder('ohosTestLabel', ohosTestLabelBuilder)
  registerComposeInteropBuilder('ohosTestWideLabel', ohosTestWideLabelBuilder)
  registerComposeInteropBuilder('ohosTestTouchTarget', ohosTestTouchTargetBuilder)
}

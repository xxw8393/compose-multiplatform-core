import {
  getComputationTestCount, getComputationTestName, getComputationTestSuite, runComputationTest, getComputationTestError,
  getInAppTestResultCount, getInAppTestResultName, getInAppTestResultPassed,
  getRenderBackendId, getRenderBackendName,
  getRenderingVisualTestCount, getRenderingVisualTestId, getRenderingVisualTestSuite, getRenderingVisualTestTitle, getRenderingVisualTestProfile,
  getRenderingVisualTestKind, getRenderingVisualTestViewportWidthPercent, getRenderingVisualTestViewportHeightPercent,
  getRenderingVisualTestViewportMinWidth, getRenderingVisualTestViewportMinHeight, getRenderingVisualTestRequiresInput,
  setRenderingVisualTestActive, setRenderingVisualTestExternalImageBytes, setRenderingVisualTestMediaResourceId,
  InAppTestArkUIViewController
} from 'libentry.so'
import { ArkUIViewController, Compose } from '@cpf-kmp-cmp/compose'
import { InternalArkUIViewController } from 'libcompose_arkui_utils.so'
import { hilog } from '@kit.PerformanceAnalysisKit'
import { registerOhosTestInteropBuilders } from './TestInterops'
import { TestLaunchOptions } from './TestLaunchOptions'
import { LtpoVoteStatusPanel } from './LtpoVoteStatusPanel'
import { TestEnv } from '../entryability/EntryAbility'

const TAG = 'ComposeTest'

const DEBUG_VISUAL_PANEL = false
const VISUAL_HOST_VP_DETECTION_MAX = 1000
const VISUAL_GOLDEN_SAMPLE_DELAY_MS = 3000
const VISUAL_GOLDEN_CAPTURE_DELAY_MS = 6000
const VISUAL_GOLDEN_SAMPLE_MAX_RETRIES = 10
const VISUAL_GOLDEN_SAMPLE_RETRY_DELAY_MS = 120

registerOhosTestInteropBuilders()

type TestStatus = 'running' | 'passed' | 'failed'

interface TestCaseResult {
  suite: string
  name: string
  status: TestStatus
  error: string
}

interface RenderingVisualTestDescriptor {
  index: number
  id: string
  suite: string
  title: string
  profile: string
  kind: string
  viewportWidthPercent: number
  viewportHeightPercent: number
  viewportMinWidth: number
  viewportMinHeight: number
  requiresInput: boolean
}

interface VisualSize {
  width: number
  height: number
}

function statusText(status: TestStatus): string {
  if (status === 'passed') {
    return 'PASS'
  }
  if (status === 'failed') {
    return 'FAIL'
  }
  return 'RUN'
}

function statusColor(status: TestStatus): string {
  if (status === 'passed') {
    return '#176B3A'
  }
  if (status === 'failed') {
    return '#B3261E'
  }
  return '#5C5F66'
}

function suiteLabel(suite: string): string {
  if (suite === 'SnapshotTests') {
    return 'Snapshot'
  }
  if (suite === 'StateTests') {
    return 'State'
  }
  if (suite === 'CollectionTests') {
    return 'Collection'
  }
  if (suite === 'IdleTests') {
    return 'Idle'
  }
  if (suite === 'rendering') {
    return 'Rendering'
  }
  return suite
}

@Entry
@Component
struct TestPage {
  @State results: TestCaseResult[] = []
  @State renderingVisualTests: RenderingVisualTestDescriptor[] = []
  @State activeRenderingVisualTestIndex: number = 0
  @State composeContentRevision: number = 0
  @State testCount: number = -1
  @State summary: string = 'Running...'
  @State selectedSuite: string = 'all'
  @State controller: ArkUIViewController | undefined = undefined
  private renderingResultsPublished: boolean = false
  private renderingVisualAutoRunStarted: boolean = false
  private visualGoldenSamplePublished: boolean = false
  private visualGoldenSampleRetries: number = 0

  aboutToAppear() {
    hilog.info(0x0001, TAG, 'TestPage aboutToAppear')
    TestEnv.uiContext = this.getUIContext()
    try {
      const resourceManager = getContext(this).resourceManager
      setRenderingVisualTestExternalImageBytes(
        resourceManager.getRawFileContentSync('image-cat.png')
      )
    } catch (e) {
      hilog.error(0x0001, TAG, `Failed to prepare external image bytes: ${e}`)
    }
    try {
      setRenderingVisualTestMediaResourceId($r('app.media.image_cat').id)
    } catch (e) {
      hilog.error(0x0001, TAG, `Failed to prepare media resource ID: ${e}`)
    }

    this.loadRenderingVisualTests()
    // A normal icon launch opens LTPO. Explicit host-driven test selection remains available.
    if (!TestLaunchOptions.isHostDrivenRenderingVisualTest()) {
      const ltpoIndex = this.renderingVisualTests.findIndex(item => item.id === 'compose.ltpo.demand.business')
      if (ltpoIndex >= 0) TestLaunchOptions.setHostDrivenRenderingVisualTest(ltpoIndex, 'ltpo-default')
    }

    try {
      this.testCount = getComputationTestCount()
      hilog.info(0x0001, TAG, `testCount=${this.testCount}`)
    } catch (e) {
      hilog.error(0x0001, TAG, `Failed to get test count: ${e}`)
      this.testCount = -2
    }

    if (TestLaunchOptions.isHostDrivenRenderingVisualTest()) {
      hilog.info(
        0x0001,
        TAG,
        `Host-driven rendering visual test requested index=${TestLaunchOptions.renderingVisualTestIndex} runId=${TestLaunchOptions.renderingVisualTestRunId}`
      )
    } else {
      this.runComputationTests()
    }
    this.runRenderingVisualTestsGate()
  }

  private loadRenderingVisualTests() {
    const cases: RenderingVisualTestDescriptor[] = []
    try {
      const count = getRenderingVisualTestCount()
      for (let i = 0; i < count; i++) {
        cases.push({
          index: i,
          id: getRenderingVisualTestId(i),
          suite: getRenderingVisualTestSuite(i),
          title: getRenderingVisualTestTitle(i),
          profile: getRenderingVisualTestProfile(i),
          kind: getRenderingVisualTestKind(i),
          viewportWidthPercent: getRenderingVisualTestViewportWidthPercent(i),
          viewportHeightPercent: getRenderingVisualTestViewportHeightPercent(i),
          viewportMinWidth: getRenderingVisualTestViewportMinWidth(i),
          viewportMinHeight: getRenderingVisualTestViewportMinHeight(i),
          requiresInput: getRenderingVisualTestRequiresInput(i) === 1
        })
      }
    } catch (e) {
      hilog.error(0x0001, TAG, `Failed to load rendering visual tests: ${e}`)
    }
    this.renderingVisualTests = cases
  }

  private activateRenderingVisualTest(index: number, settled?: (passed: boolean) => void) {
    this.activeRenderingVisualTestIndex = index
    this.composeContentRevision++
    this.renderingResultsPublished = false
    this.visualGoldenSamplePublished = false
    this.visualGoldenSampleRetries = 0
    this.controller = undefined
    setTimeout(() => {
      try {
        setRenderingVisualTestActive(index)
        this.composeContentRevision++
        this.controller = InAppTestArkUIViewController() as ArkUIViewController
        hilog.info(0x0001, TAG, `Activated rendering visual test index=${index}`)
        setTimeout(() => {
          this.publishVisualGoldenSample(this.renderingVisualTests[index])
        }, VISUAL_GOLDEN_SAMPLE_DELAY_MS)
        this.pollInAppTestResults(this.renderingVisualTests[index], settled)
      } catch (e) {
        hilog.error(0x0001, TAG, `activateRenderingVisualTest failed: ${e}`)
        this.addResult('rendering', `activate-visual-case-${index}`, 'failed', String(e))
        if (settled !== undefined) {
          settled(false)
        }
      }
    }, 80)
  }

  private addResult(suite: string, name: string, status: TestStatus, error: string = '') {
    this.results.push({ suite: suite, name: name, status: status, error: error })
    const message = `${statusText(status)}: ${suite}.${name}${error.length > 0 ? ` - ${error}` : ''}`
    if (status === 'failed') {
      hilog.error(0x0001, TAG, message)
    } else {
      hilog.info(0x0001, TAG, message)
    }
  }

  private runComputationTests() {
    hilog.info(0x0001, TAG, 'Running computation tests...')
    try {
      const count = getComputationTestCount()
      let passed = 0
      let failed = 0
      for (let i = 0; i < count; i++) {
        const suite = getComputationTestSuite(i)
        const name = getComputationTestName(i)
        const result = runComputationTest(i)
        if (result !== 0) {
          const error = getComputationTestError()
          this.addResult(suite, name, 'failed', error)
          failed++
        } else {
          this.addResult(suite, name, 'passed')
          passed++
        }
      }
      hilog.info(0x0001, TAG, `Computation: Total=${count}, Passed=${passed}, Failed=${failed}`)
    } catch (e) {
      hilog.error(0x0001, TAG, `Exception: ${e}`)
      this.addResult('runtime', 'test-registry', 'failed', String(e))
    }
    this.updateSummary()
  }

  private publishRenderBackendMarker() {
    // Reusable RENDER_BACKEND/RENDER_BACKEND_FAIL publisher. Called AFTER the
    // VISUAL_CASES_START line so the backend query lands inside the current
    // runId slice the Python gate polls; publishing it before START would place
    // it outside the slice and the gate could never verify the backend for this
    // case (or leak a stale backend from a prior run).
    try {
      hilog.info(0x0001, TAG, `RENDER_BACKEND id=${getRenderBackendId()} name=${getRenderBackendName()}`)
    } catch (e) {
      hilog.error(0x0001, TAG, `RENDER_BACKEND_FAIL error=${e}`)
    }
  }

  private runRenderingVisualTestsGate() {
    if (this.renderingVisualAutoRunStarted) {
      return
    }
    this.renderingVisualAutoRunStarted = true

    const total = this.renderingVisualTests.length
    hilog.info(0x0001, TAG, `VISUAL_CASES_CATALOG total=${total}`)
    if (total === 0) {
      hilog.info(0x0001, TAG, 'VISUAL_CASES_DONE total=0 passed=0 failed=0')
      return
    }

    if (TestLaunchOptions.isHostDrivenRenderingVisualTest()) {
      const index = Math.floor(TestLaunchOptions.renderingVisualTestIndex)
      if (index < 0 || index >= total) {
        hilog.error(0x0001, TAG, `VISUAL_CASE_FAIL id=unknown index=${index} reason=out_of_range total=${total}`)
        hilog.info(0x0001, TAG, `VISUAL_CASES_DONE total=1 passed=0 failed=1 catalogTotal=${total}`)
        return
      }
      hilog.info(
        0x0001,
        TAG,
        `VISUAL_CASES_START total=1 catalogTotal=${total} hostDriven=true index=${index} runId=${TestLaunchOptions.renderingVisualTestRunId}`
      )
      // Host-driven marker order: VISUAL_CASES_START first, then publish
      // RENDER_BACKEND/RENDER_BACKEND_FAIL (inside the runId slice), then run
      // the scene. The backend query must follow START so the Python gate can
      // verify it within this run's slice.
      this.publishRenderBackendMarker()
      this.runHostDrivenRenderingVisualTestAt(index, total)
      return
    }

    hilog.info(0x0001, TAG, `VISUAL_CASES_START total=${total} hostDriven=false`)
    this.publishRenderBackendMarker()
    this.runRenderingVisualTestAt(0, 0, 0)
  }

  private runHostDrivenRenderingVisualTestAt(index: number, catalogTotal: number) {
    const visualTest = this.renderingVisualTests[index]
    this.activateRenderingVisualTest(index, (casePassed: boolean) => {
      if (casePassed) {
        this.addResult('visual', visualTest.id, 'passed')
        hilog.info(0x0001, TAG, `VISUAL_CASE_PASS id=${visualTest.id} index=${index}`)
        hilog.info(0x0001, TAG, `VISUAL_CASE_DONE id=${visualTest.id} index=${index} passed=1 failed=0 catalogTotal=${catalogTotal}`)
        hilog.info(0x0001, TAG, `VISUAL_CASES_DONE total=1 passed=1 failed=0 catalogTotal=${catalogTotal}`)
      } else {
        this.addResult('visual', visualTest.id, 'failed')
        hilog.error(0x0001, TAG, `VISUAL_CASE_FAIL id=${visualTest.id} index=${index}`)
        hilog.info(0x0001, TAG, `VISUAL_CASE_DONE id=${visualTest.id} index=${index} passed=0 failed=1 catalogTotal=${catalogTotal}`)
        hilog.info(0x0001, TAG, `VISUAL_CASES_DONE total=1 passed=0 failed=1 catalogTotal=${catalogTotal}`)
      }
      this.updateSummary()
    })
  }

  private runRenderingVisualTestAt(index: number, passed: number, failed: number) {
    if (index >= this.renderingVisualTests.length) {
      hilog.info(0x0001, TAG, `VISUAL_CASES_DONE total=${this.renderingVisualTests.length} passed=${passed} failed=${failed}`)
      this.updateSummary()
      return
    }

    const visualTest = this.renderingVisualTests[index]
    this.activateRenderingVisualTest(index, (casePassed: boolean) => {
      if (casePassed) {
        if (index > 0 && this.renderingVisualTests[index - 1].kind === 'ArkUIView') {
          const prevId = this.renderingVisualTests[index - 1].id
          const disposeMarker = `rendering.visual_case.${prevId}.arkts_aboutToDisappear_event`
          if (!this.inAppTestResultPassed(disposeMarker)) {
            this.addResult('visual', visualTest.id, 'failed')
            hilog.error(0x0001, TAG, `VISUAL_CASE_FAIL id=${visualTest.id} index=${index} (prev ${prevId} aboutToDisappear not fired)`)
            this.runRenderingVisualTestAt(index + 1, passed, failed + 1)
            return
          }
        }
        this.addResult('visual', visualTest.id, 'passed')
        hilog.info(0x0001, TAG, `VISUAL_CASE_PASS id=${visualTest.id} index=${index}`)
        this.runRenderingVisualTestAt(index + 1, passed + 1, failed)
      } else {
        this.addResult('visual', visualTest.id, 'failed')
        hilog.error(0x0001, TAG, `VISUAL_CASE_FAIL id=${visualTest.id} index=${index}`)
        this.runRenderingVisualTestAt(index + 1, passed, failed + 1)
      }
    })
  }

  private requiredRenderingVisualMarkers(visualTest: RenderingVisualTestDescriptor): string[] {
    const prefix = `rendering.visual_case.${visualTest.id}`
    const markers = [
      `${prefix}.selected`,
      `${prefix}.compose_controller_content_composed`
    ]
    if (visualTest.kind === 'Compose') {
      markers.push(`${prefix}.compose_visual_content_composed`)
      return markers
    }
    markers.push(
      `${prefix}.arkts_onAppear_event`,
      `${prefix}.arkts_onAreaChange_event`,
      `${prefix}.arkts_visual_bounds_valid`,
      `${prefix}.arkts_visual_visible_area`
    )
    if (visualTest.requiresInput) {
      markers.push(`${prefix}.arkts_click_event`)
    }
    return markers
  }

  private inAppTestResultPassed(name: string): boolean {
    const count = getInAppTestResultCount()
    for (let i = 0; i < count; i++) {
      if (getInAppTestResultName(i) === name) {
        return getInAppTestResultPassed(i) === 1
      }
    }
    return false
  }

  private isValidNumber(value: number): boolean {
    return !Number.isNaN(value) && value !== Infinity && value !== -Infinity
  }

  private bounded(value: number, minValue: number, maxValue: number): number {
    return Math.min(Math.max(value, minValue), maxValue)
  }

  private visualChildSize(visualTest: RenderingVisualTestDescriptor, stageWidth: number, stageHeight: number): VisualSize {
    const widthPercent = this.bounded(visualTest.viewportWidthPercent, 1, 100)
    const heightPercent = this.bounded(visualTest.viewportHeightPercent, 1, 100)
    const minWidth = Math.min(visualTest.viewportMinWidth, stageWidth)
    const minHeight = Math.min(visualTest.viewportMinHeight, stageHeight)
    return {
      width: this.bounded(Math.floor(stageWidth * widthPercent / 100), minWidth, stageWidth),
      height: this.bounded(Math.floor(stageHeight * heightPercent / 100), minHeight, stageHeight)
    }
  }

  private retryVisualGoldenSample(visualTest: RenderingVisualTestDescriptor | undefined, reason: string) {
    if (visualTest !== undefined && this.visualGoldenSampleRetries < VISUAL_GOLDEN_SAMPLE_MAX_RETRIES) {
      this.visualGoldenSampleRetries++
      setTimeout(() => {
        this.publishVisualGoldenSample(visualTest)
      }, VISUAL_GOLDEN_SAMPLE_RETRY_DELAY_MS)
      return
    }
    hilog.error(
      0x0001,
      TAG,
      `VISUAL_GOLDEN_SAMPLE_FAIL id=${visualTest?.id ?? 'unknown'} reason=${reason} retries=${this.visualGoldenSampleRetries}`
    )
  }

  private publishVisualGoldenSample(visualTest: RenderingVisualTestDescriptor | undefined) {
    if (this.visualGoldenSamplePublished || visualTest === undefined) {
      return
    }
    try {
      const info = this.getUIContext().getComponentUtils().getRectangleById('compose-test-stage')
      const rawStageWidth = info.size.width
      const rawStageHeight = info.size.height
      const stageUsesVp = rawStageWidth > 0 && rawStageWidth <= VISUAL_HOST_VP_DETECTION_MAX &&
        rawStageHeight > 0 && rawStageHeight <= VISUAL_HOST_VP_DETECTION_MAX
      const stageX = stageUsesVp ? vp2px(info.screenOffset.x) : info.screenOffset.x
      const stageY = stageUsesVp ? vp2px(info.screenOffset.y) : info.screenOffset.y
      const stageWidth = stageUsesVp ? vp2px(rawStageWidth) : rawStageWidth
      const stageHeight = stageUsesVp ? vp2px(rawStageHeight) : rawStageHeight
      if (
        !this.isValidNumber(stageX) || !this.isValidNumber(stageY) ||
        !this.isValidNumber(stageWidth) || !this.isValidNumber(stageHeight) ||
        stageX < 0 || stageY < 0 || stageWidth <= 0 || stageHeight <= 0
      ) {
        this.retryVisualGoldenSample(visualTest, 'invalid_stage_bounds')
        return
      }

      const child = this.visualChildSize(visualTest, stageWidth, stageHeight)
      const x = Math.round(stageX + (stageWidth - child.width) / 2)
      const y = Math.round(stageY + (stageHeight - child.height) / 2)
      const width = Math.round(child.width)
      const height = Math.round(child.height)
      hilog.info(
        0x0001,
        TAG,
        `VISUAL_GOLDEN_SAMPLE id=${visualTest.id} golden=${visualTest.id.replace(/\./g, '_')} x=${x} y=${y} width=${width} height=${height} input=${visualTest.requiresInput ? 'true' : 'false'} channelTolerance=0 maxDiffPixels=0 maxDiffPercent=0`
      )
      this.visualGoldenSamplePublished = true
    } catch (e) {
      this.retryVisualGoldenSample(visualTest, `stage_lookup_failed error=${e}`)
    }
  }

  private missingRenderingVisualMarkers(visualTest: RenderingVisualTestDescriptor): string[] {
    const missing: string[] = []
    this.requiredRenderingVisualMarkers(visualTest).forEach((name: string) => {
      if (!this.inAppTestResultPassed(name)) {
        missing.push(name)
      }
    })
    return missing
  }

  private pollInAppTestResults(visualTest: RenderingVisualTestDescriptor | undefined, settled?: (passed: boolean) => void) {
    let attempts = 0
    const maxAttempts = 20
    const pollFn = (): void => {
      attempts++
      try {
        const count = getInAppTestResultCount()
        const missingMarkers = visualTest === undefined ? [] : this.missingRenderingVisualMarkers(visualTest)
        const visualTestReady = visualTest === undefined || missingMarkers.length === 0
        if (count > 0 && visualTestReady && !this.renderingResultsPublished) {
          let passed = 0
          let failed = 0
          this.renderingResultsPublished = true
          this.results = this.results.filter(r => r.suite !== 'rendering')
          for (let i = 0; i < count; i++) {
            const name = getInAppTestResultName(i)
            const passedFlag = getInAppTestResultPassed(i)
            if (passedFlag === 1) {
              this.addResult('rendering', name, 'passed')
              passed++
            } else {
              this.addResult('rendering', name, 'failed')
              failed++
            }
          }
          hilog.info(0x0001, TAG, `Rendering: Total=${count}, Passed=${passed}, Failed=${failed}`)
          this.updateSummary()
          this.publishVisualGoldenSample(visualTest)
          if (settled !== undefined) {
            if (TestLaunchOptions.isHostDrivenRenderingVisualTest()) {
              settled(failed === 0)
            } else {
              setTimeout(() => {
                settled(failed === 0)
              }, VISUAL_GOLDEN_CAPTURE_DELAY_MS)
            }
          }
        } else if (attempts < maxAttempts && !this.renderingResultsPublished) {
          setTimeout(pollFn, 1000)
        } else {
          if (!this.renderingResultsPublished) {
            const error = visualTest === undefined
              ? 'No rendering test results found (timeout)'
              : `Missing visual markers for ${visualTest.id}: ${missingMarkers.join(',')}`
            hilog.error(0x0001, TAG, error)
            this.addResult('rendering', 'visual-case-polling', 'failed', error)
            if (settled !== undefined) {
              settled(false)
            }
          }
          this.updateSummary()
        }
      } catch (e) {
        if (attempts < maxAttempts) {
          setTimeout(pollFn, 1000)
        } else {
          this.addResult('rendering', 'result-polling', 'failed', String(e))
          this.updateSummary()
          if (settled !== undefined) {
            settled(false)
          }
        }
      }
    }
    setTimeout(pollFn, 1000)
  }

  private updateSummary() {
    const total = this.results.length
    const passed = this.results.filter(r => r.status === 'passed').length
    const failed = this.results.filter(r => r.status === 'failed').length
    this.summary = `Total ${total} / Passed ${passed} / Failed ${failed}`
    hilog.info(0x0001, TAG, this.summary)
  }

  private suites(): string[] {
    const suites: string[] = ['all']
    this.results.forEach((result: TestCaseResult) => {
      if (suites.indexOf(result.suite) < 0) {
        suites.push(result.suite)
      }
    })
    return suites
  }

  private visibleResults(): TestCaseResult[] {
    if (this.selectedSuite === 'all') {
      return this.results
    }
    return this.results.filter(r => r.suite === this.selectedSuite)
  }

  @Builder
  private RenderingVisualTestStrip() {
    Column() {
      Row() {
        Text('Rendering visual tests')
          .fontSize(12)
          .fontColor('#42474E')
          .fontWeight(FontWeight.Medium)
        Text(`${this.renderingVisualTests[this.activeRenderingVisualTestIndex]?.suite ?? '-'}: ${this.renderingVisualTests[this.activeRenderingVisualTestIndex]?.title ?? '-'}`)
          .fontSize(11)
          .fontColor('#5C5F66')
          .maxLines(1)
          .textOverflow({ overflow: TextOverflow.Ellipsis })
          .layoutWeight(1)
          .margin({ left: 8 })
      }
      .width('100%')
      .height(22)

      Scroll() {
        Row() {
          ForEach(this.renderingVisualTests, (item: RenderingVisualTestDescriptor) => {
            Button(`${item.index + 1}`)
              .id(`visual-case-${item.id}`)
              .height(34)
              .width(38)
              .fontSize(11)
              .fontColor(this.activeRenderingVisualTestIndex === item.index ? Color.White : '#1F2328')
              .backgroundColor(this.activeRenderingVisualTestIndex === item.index ? '#8250DF' : '#EAEF2F8')
              .margin({ right: 6 })
              .onClick(() => {
                this.activateRenderingVisualTest(item.index)
              })
          })
        }
      }
      .width('100%')
      .height(40)
      .scrollable(ScrollDirection.Horizontal)
      .scrollBar(BarState.Off)
    }
    .width('100%')
    .height(64)
    .margin({ bottom: 6 })
  }

  @Builder
  private StageContent() {
    Stack() {
      if (this.controller !== undefined) {
        Compose({
          controller: this.controller,
          libraryName: 'entry',
          onBackPressed: () => false
        })
          .id(`compose-test-content-${this.activeRenderingVisualTestIndex}-${this.composeContentRevision}`)
          .width('100%')
          .height('100%')
      }
    }
    .id('compose-test-stage')
    .width('100%')
    .height('100%')
    .backgroundColor(Color.White)
  }

  @Builder
  private SuiteTabs() {
    Scroll() {
      Row() {
        ForEach(this.suites(), (suite: string) => {
          Button(suiteLabel(suite))
            .id(`suite-${suite}`)
            .height(34)
            .fontSize(11)
            .fontColor(this.selectedSuite === suite ? Color.White : '#1F2328')
            .backgroundColor(this.selectedSuite === suite ? '#1F6FEB' : '#EAEF2F8')
            .margin({ right: 6 })
            .padding({ left: 12, right: 12 })
            .onClick(() => {
              this.selectedSuite = suite
            })
        })
      }
    }
    .width('100%')
    .height(42)
    .scrollable(ScrollDirection.Horizontal)
    .scrollBar(BarState.Off)
  }

  @Builder
  private DebugDashboard() {
    Column() {
      Column() {
        Text('Compose OHOS Test Gate')
          .fontSize(18)
          .fontWeight(FontWeight.Medium)
          .fontColor('#1F2328')
          .maxLines(1)
          .textOverflow({ overflow: TextOverflow.Ellipsis })
          .width('100%')
        Text(this.summary)
          .id('compose-test-summary')
          .fontSize(14)
          .fontColor(this.results.some(r => r.status === 'failed') ? '#B3261E' : '#176B3A')
          .maxLines(1)
          .width('100%')
      }
      .width('100%')
      .height(54)
      .alignItems(HorizontalAlign.Start)

      Column() {
        this.RenderingVisualTestStrip()
        this.StageContent()
        Text(`Viewport ${this.renderingVisualTests[this.activeRenderingVisualTestIndex]?.profile ?? 'unknown'}. active: ${this.renderingVisualTests[this.activeRenderingVisualTestIndex]?.id ?? 'unknown'}`)
          .fontSize(11)
          .fontColor('#5C5F66')
          .maxLines(1)
          .textOverflow({ overflow: TextOverflow.Ellipsis })
          .margin({ top: 6, bottom: 8 })
      }
      .width('100%')
      .height(360)
      .alignItems(HorizontalAlign.Center)

      Column() {
        this.SuiteTabs()
        List() {
          ForEach(this.visibleResults(), (item: TestCaseResult) => {
            ListItem() {
              Row() {
                Text(statusText(item.status))
                  .fontSize(11)
                  .fontColor(Color.White)
                  .textAlign(TextAlign.Center)
                  .backgroundColor(statusColor(item.status))
                  .width(42)
                  .height(22)
                Column() {
                  Text(`${item.suite}.${item.name}`)
                    .fontSize(12)
                    .fontColor('#1F2328')
                    .maxLines(1)
                    .textOverflow({ overflow: TextOverflow.Ellipsis })
                  if (item.error.length > 0) {
                    Text(item.error)
                      .fontSize(11)
                      .fontColor('#B3261E')
                      .maxLines(2)
                      .textOverflow({ overflow: TextOverflow.Ellipsis })
                  }
                }
                .layoutWeight(1)
                .margin({ left: 8 })
              }
              .width('100%')
              .padding({ top: 5, bottom: 5 })
            }
          })
        }
        .id('compose-test-results')
        .width('100%')
        .layoutWeight(1)
      }
      .width('100%')
      .layoutWeight(1)
    }
    .width('100%')
    .height('100%')
    .padding({ left: 16, right: 16, top: 14, bottom: 12 })
    .backgroundColor(Color.White)
  }

  build() {
    if (this.renderingVisualTests[this.activeRenderingVisualTestIndex]?.id === 'compose.ltpo.demand.business') {
      Column() {
        if (this.controller !== undefined) {
          LtpoVoteStatusPanel({ controllerId: (this.controller as InternalArkUIViewController).getId(), backend: getRenderBackendName() })
        }
        Column() { this.StageContent() }
          .width('100%')
          .layoutWeight(1)
      }
      .width('100%')
      .height('100%')
      .backgroundColor(Color.White)
    } else if (DEBUG_VISUAL_PANEL) {
      this.DebugDashboard()
    } else {
      Stack() {
        this.StageContent()
      }
      .width('100%')
      .height('100%')
      .backgroundColor(Color.White)
    }
  }
}

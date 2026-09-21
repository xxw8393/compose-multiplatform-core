export const RENDERING_VISUAL_TEST_INDEX_PARAMETER = 'composeRenderingVisualTestIndex'
export const RENDERING_VISUAL_TEST_RUN_ID_PARAMETER = 'composeRenderingVisualTestRunId'

export class TestLaunchOptions {
  static renderingVisualTestIndex: number = -1
  static renderingVisualTestRunId: string = ''

  static setHostDrivenRenderingVisualTest(index: number, runId: string): void {
    TestLaunchOptions.renderingVisualTestIndex = index
    TestLaunchOptions.renderingVisualTestRunId = runId
  }

  static clearHostDrivenRenderingVisualTest(): void {
    TestLaunchOptions.renderingVisualTestIndex = -1
    TestLaunchOptions.renderingVisualTestRunId = ''
  }

  static isHostDrivenRenderingVisualTest(): boolean {
    return TestLaunchOptions.renderingVisualTestIndex >= 0
  }
}

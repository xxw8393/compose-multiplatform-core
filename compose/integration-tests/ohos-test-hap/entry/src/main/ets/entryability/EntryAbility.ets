import { AbilityConstant, UIAbility, Want } from '@kit.AbilityKit';
import { window } from '@kit.ArkUI';
import { hilog } from '@kit.PerformanceAnalysisKit';
import {
  TestLaunchOptions,
  RENDERING_VISUAL_TEST_INDEX_PARAMETER,
  RENDERING_VISUAL_TEST_RUN_ID_PARAMETER
} from '../pages/TestLaunchOptions';

const TAG = 'ComposeTest';

// Test-only holder: populated by TestPage.aboutToAppear so synchronous Hypium cases can
// read a real UIContext (OpenHarmonyTestRunner.onRun starts EntryAbility and waits for
// uiContext before hypiumTest — PreCompose's main path needs a valid UIContext for FrameNode).
export class TestEnv {
  public static uiContext: UIContext | null = null;
}

function parameterAsNumber(parameters: Record<string, Object> | undefined, key: string): number {
  const value = parameters?.[key];
  if (typeof value === 'number') {
    return value;
  }
  if (typeof value === 'string') {
    const parsed = Number(value);
    return Number.isNaN(parsed) ? -1 : parsed;
  }
  return -1;
}

function parameterAsString(parameters: Record<string, Object> | undefined, key: string): string {
  const value = parameters?.[key];
  return typeof value === 'string' ? value : '';
}

export default class EntryAbility extends UIAbility {
  onCreate(want: Want, launchParam: AbilityConstant.LaunchParam): void {
    this.updateLaunchOptions(want);
    hilog.info(0x0001, TAG, 'EntryAbility onCreate');
  }

  onNewWant(want: Want, launchParam: AbilityConstant.LaunchParam): void {
    this.updateLaunchOptions(want);
    hilog.info(0x0001, TAG, 'EntryAbility onNewWant');
  }

  onDestroy(): void {}

  onWindowStageCreate(windowStage: window.WindowStage): void {
    hilog.info(0x0001, TAG, 'EntryAbility onWindowStageCreate');
    try {
      windowStage.loadContent('pages/TestPage');
      hilog.info(0x0001, TAG, 'EntryAbility loadContent pages/TestPage requested');
    } catch (e) {
      hilog.error(0x0001, TAG, `EntryAbility loadContent failed: ${e}`);
      throw new Error(String(e));
    }
  }

  onWindowStageDestroy(): void {}

  onForeground(): void {}

  onBackground(): void {}

  private updateLaunchOptions(want: Want): void {
    const parameters = want.parameters as Record<string, Object> | undefined;
    const renderingVisualTestIndex = parameterAsNumber(parameters, RENDERING_VISUAL_TEST_INDEX_PARAMETER);
    if (renderingVisualTestIndex >= 0) {
      const runId = parameterAsString(parameters, RENDERING_VISUAL_TEST_RUN_ID_PARAMETER);
      TestLaunchOptions.setHostDrivenRenderingVisualTest(renderingVisualTestIndex, runId);
      hilog.info(
        0x0001,
        TAG,
        `Host-driven rendering visual test launch index=${renderingVisualTestIndex} runId=${runId}`
      );
      return;
    }
    TestLaunchOptions.clearHostDrivenRenderingVisualTest();
  }
}

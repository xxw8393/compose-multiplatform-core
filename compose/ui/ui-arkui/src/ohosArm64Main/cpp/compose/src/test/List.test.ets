import renderFrameManagerTest from './RenderFrameManager.test';
import localUnitTest from './LocalUnit.test';
import windowStageManagerRecoveryTest from './WindowStageManagerRecovery.test';
import routerPageLifecycleTest from './RouterPageLifecycle.test';
import localeProviderSystemReadsTest from './LocaleProviderSystemReads.test';
import nativeTranslationTest from './NativeTranslation.test';

export default function testsuite() {
  localUnitTest();
  renderFrameManagerTest();
  windowStageManagerRecoveryTest();
  routerPageLifecycleTest();
  localeProviderSystemReadsTest();
  nativeTranslationTest();
}

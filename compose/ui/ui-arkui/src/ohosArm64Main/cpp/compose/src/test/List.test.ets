import localUnitTest from './LocalUnit.test';
import windowStageManagerRecoveryTest from './WindowStageManagerRecovery.test';
import routerPageLifecycleTest from './RouterPageLifecycle.test';
import localeProviderSystemReadsTest from './LocaleProviderSystemReads.test';

export default function testsuite() {
  localUnitTest();
  windowStageManagerRecoveryTest();
  routerPageLifecycleTest();
  localeProviderSystemReadsTest();
}

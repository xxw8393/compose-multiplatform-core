/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 */
import { describe, it, expect } from '@ohos/hypium';
import {
  initLocaleAndStringProviders,
  LocaleAndStringProvider,
  LocaleSystemReads,
} from '../main/ets/compose/locale/LocaleProvider';

export default function localeProviderSystemReadsTest() {
  describe('LocaleProviderSystemReads', () => {
    const buildProvider = (reads: LocaleSystemReads): LocaleAndStringProvider =>
      initLocaleAndStringProviders(undefined, null, reads);

    it('pinned app language different from system locale is returned as is', 0, () => {
      const provider = buildProvider({
        getSystemLocale: () => 'en-Latn',
        getSystemLocaleInstance: () => new Intl.Locale('en-Latn'),
        getAppPreferredLanguage: () => 'zh-Hans',
      });
      expect(provider.__locale_getApplicationLanguageTag()).assertEqual('zh-Hans');
      expect(provider.__locale_getLanguageTag()).assertEqual('zh-Hans');
    });

    it('app language matching the system-derived tag is treated as following the system', 0, () => {
      // Observed on device: getAppPreferredLanguage returns the system-derived tag
      // (e.g. 'en-Latn') instead of 'default' when the app follows the system.
      const provider = buildProvider({
        getSystemLocale: () => 'en-Latn',
        getSystemLocaleInstance: () => new Intl.Locale('en-Latn'),
        getAppPreferredLanguage: () => 'en-Latn',
        getPreferredLanguageList: () => ['en-US', 'zh-Hans'],
      });
      expect(provider.__locale_getApplicationLanguageTag()).assertEqual('');
      // The preferred language list keeps the region (en-US) that the system locale (en-Latn) loses.
      expect(provider.__locale_getLanguageTag()).assertEqual('en-US');
    });

    it('legacy default marker still follows the system preferred language list', 0, () => {
      const provider = buildProvider({
        getSystemLocale: () => 'zh-Hans-CN',
        getSystemLocaleInstance: () => new Intl.Locale('zh-Hans-CN'),
        getAppPreferredLanguage: () => 'default',
        getPreferredLanguageList: () => ['en-US'],
      });
      expect(provider.__locale_getApplicationLanguageTag()).assertEqual('');
      expect(provider.__locale_getLanguageTag()).assertEqual('en-US');
    });

    it('region prefers the locale instance region when present', 0, () => {
      const provider = buildProvider({
        getSystemLocale: () => 'zh-CN',
        getSystemLocaleInstance: () => new Intl.Locale('zh-CN'),
        getSystemRegion: () => 'US',
      });
      expect(provider.__locale_getRegion()).assertEqual('CN');
    });

    it('region falls back to the system region setting when the locale has no region', 0, () => {
      const provider = buildProvider({
        getSystemLocale: () => 'en-Latn',
        getSystemLocaleInstance: () => new Intl.Locale('en-Latn'),
        getSystemRegion: () => 'US',
      });
      expect(provider.__locale_getRegion()).assertEqual('US');
    });

    it('preferred language entry region is replaced by the system region setting', 0, () => {
      // Language English (list entry en-US) + region United Kingdom must resolve to en-GB:
      // the entry's own region is only the language-variant default.
      const provider = buildProvider({
        getSystemLocale: () => 'en-Latn',
        getSystemLocaleInstance: () => new Intl.Locale('en-Latn'),
        getAppPreferredLanguage: () => 'default',
        getPreferredLanguageList: () => ['en-US'],
        getSystemRegion: () => 'GB',
      });
      expect(provider.__locale_getLanguageTag()).assertEqual('en-GB');
      expect(provider.__locale_getRegion()).assertEqual('GB');
    });

    it('preferred language entry keeps its script when the region is replaced', 0, () => {
      const provider = buildProvider({
        getSystemLocale: () => 'zh-Hans-CN',
        getSystemLocaleInstance: () => new Intl.Locale('zh-Hans-CN'),
        getAppPreferredLanguage: () => 'default',
        getPreferredLanguageList: () => ['zh-Hans-CN'],
        getSystemRegion: () => 'GB',
      });
      expect(provider.__locale_getLanguageTag()).assertEqual('zh-Hans-GB');
      expect(provider.__locale_getScript()).assertEqual('Hans');
    });
  });
}

/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 */
import { describe, it, expect } from '@ohos/hypium';
import {
  initLocaleAndStringProviders,
  LocaleAndStringProvider,
  LocaleSystemReads,
  skeletonToIntlOptions,
  uyghurYmdIsMonthFirst,
  uyghurYmdOrderForApi,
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

    // 2024-03-15 and 2024-03-03 as UTC civil days. March 15 can tell month-first from day-first.
    // March 3 cannot: both orders print 3/3/2024.
    const march15Utc = Date.UTC(2024, 2, 15);
    const march3Utc = Date.UTC(2024, 2, 3);

    it('ug-CN yMd below API 24 rewrites a month-first result to day/month/year', 0, () => {
      expect(uyghurYmdIsMonthFirst('3/15/2024', march15Utc)).assertEqual(true);
      expect(uyghurYmdOrderForApi('3/15/2024', march15Utc, 23)).assertEqual('15/3/2024');
    });

    it('ug-CN yMd below API 24 keeps a result that is already day/month/year', 0, () => {
      expect(uyghurYmdIsMonthFirst('15/3/2024', march15Utc)).assertEqual(false);
      expect(uyghurYmdOrderForApi('15/3/2024', march15Utc, 23)).assertEqual('15/3/2024');
    });

    it('ug-CN yMd does not guess an order when the day and the month are the same number', 0, () => {
      expect(uyghurYmdIsMonthFirst('3/3/2024', march3Utc)).assertEqual(false);
      expect(uyghurYmdOrderForApi('3/3/2024', march3Utc, 23)).assertEqual('3/3/2024');
    });

    it('ug-CN yMd does not treat a result with no digits as month-first', 0, () => {
      expect(uyghurYmdIsMonthFirst('March', march15Utc)).assertEqual(false);
      expect(uyghurYmdOrderForApi('March', march15Utc, 23)).assertEqual('March');
    });

    it('ug-CN yMd on API 24 and above keeps the system result', 0, () => {
      expect(uyghurYmdOrderForApi('3/15/2024', march15Utc, 24)).assertEqual('3/15/2024');
    });

    it('yMd keeps a numeric 4-digit year when the skeleton API is unavailable', 0, () => {
      // API 17 falls back to Intl. dateStyle 'short' is M/d/yy (3/15/24).
      expect(skeletonToIntlOptions('yMd')).assertDeepEquals({
        year: 'numeric',
        month: 'numeric',
        day: 'numeric',
      });
      const formatted = new Intl.DateTimeFormat('en-US', skeletonToIntlOptions('yMd'))
        .format(new Date(2024, 2, 15));
      expect(formatted).assertContain('2024');
    });

    it('other date skeletons still use the short date style', 0, () => {
      expect(skeletonToIntlOptions('yMMMd')).assertDeepEquals({ dateStyle: 'short' });
    });

    it('time-only skeletons still use the short time style', 0, () => {
      expect(skeletonToIntlOptions('jm')).assertDeepEquals({ timeStyle: 'short' });
    });
  });
}

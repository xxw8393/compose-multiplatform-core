import { i18n, intl } from '@kit.LocalizationKit';
import {
  common,
  Want,
  ConfigurationConstant,
  abilityAccessCtrl,
  bundleManager,
  Permissions,
  PermissionRequestResult,
} from '@kit.AbilityKit';
import pasteboard from '@ohos.pasteboard';
import { deviceInfo } from '@kit.BasicServicesKit';
import ComposeLogger from '../logger/ComposeLogger';
import { Messenger } from '../messenger/Messenger';

const TAG = "LocaleProvider";

/** ArkTS → Kotlin: clear focus before READ_PASTEBOARD permission dialog (Huawei IME workaround). */
const MSG_PROACTIVE_CLEAR_FOCUS_BEFORE_PASTEBOARD_PERMISSION =
  'compose.ui:Ime.proactiveClearFocusBeforePasteboardPermission';

const READ_PASTEBOARD_PERMISSION: Permissions = 'ohos.permission.READ_PASTEBOARD' as Permissions;

let pasteboardPermissionDeclaredCache: boolean | undefined = undefined;
/** Session flag: user denied READ_PASTEBOARD; skip clear-focus and re-request until app restart. */
let pasteboardPermissionUserDenied = false;
/** Fallback when READ_PASTEBOARD is not declared: same-app copy→paste. */
let inProcessClipboardCache: string = '';

/**
 * Interface for parsed language tag result
 */
interface ParsedLocaleInfo {
  languageTag: string;
  language: string;
  script: string;
  region: string;
  isRtl: boolean;
}

/**
 * Convert locale identifier to language tag format
 * Example: Convert "tr_TR" to "tr-TR" format
 */
const convertLocaleIdentifierToLanguageTag = (localeIdentifier: string): string => {
  if (!localeIdentifier) {
    return 'zh-CN'
  }
  // Convert "tr_TR" to "tr-TR" format, or keep "tr-TR" as is
  return localeIdentifier.replace('_', '-')
}

function isPasteboardReadPermissionDeclared(): boolean {
  if (pasteboardPermissionDeclaredCache !== undefined) {
    return pasteboardPermissionDeclaredCache;
  }
  try {
    const flags = bundleManager.BundleFlag.GET_BUNDLE_INFO_WITH_REQUESTED_PERMISSION;
    const bundleInfo = bundleManager.getBundleInfoForSelfSync(flags);
    const details = bundleInfo.reqPermissionDetails ?? [];
    pasteboardPermissionDeclaredCache = details.some(
      (detail) => detail.name === READ_PASTEBOARD_PERMISSION,
    );
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e);
    ComposeLogger.w(TAG, `isPasteboardReadPermissionDeclared: ${msg}`);
    pasteboardPermissionDeclaredCache = false;
  }
  return pasteboardPermissionDeclaredCache;
}

function isPasteboardReadPermissionGranted(ctx: common.UIAbilityContext): boolean {
  try {
    const atManager = abilityAccessCtrl.createAtManager();
    const tokenId = ctx.applicationInfo.accessTokenId;
    const status = atManager.checkAccessTokenSync(tokenId, READ_PASTEBOARD_PERMISSION);
    return status === abilityAccessCtrl.GrantStatus.PERMISSION_GRANTED;
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e);
    ComposeLogger.w(TAG, `isPasteboardReadPermissionGranted: ${msg}`);
    return false;
  }
}

function needsPasteboardPermissionFromUser(ctx: common.UIAbilityContext | undefined): boolean {
  if (!ctx) {
    return false;
  }
  return !isPasteboardReadPermissionGranted(ctx);
}

/**
 * Request READ_PASTEBOARD when needed (fire-and-forget). Clears focus only on the first request
 * while permission is declared and not yet granted. After user denies, skips clear-focus and
 * re-request for the rest of the session. Skips entirely when undeclared.
 */
function requestPasteboardPermissionIfNeeded(
  ctx: common.UIAbilityContext | undefined,
  messenger?: Messenger | null,
): void {
  if (!ctx) {
    return;
  }
  if (!isPasteboardReadPermissionDeclared()) {
    return;
  }
  if (!needsPasteboardPermissionFromUser(ctx)) {
    ComposeLogger.d(TAG, 'requestPasteboardPermissionIfNeeded: already granted, skip');
    return;
  }
  if (pasteboardPermissionUserDenied) {
    ComposeLogger.d(TAG, 'requestPasteboardPermissionIfNeeded: user denied earlier, skip');
    return;
  }
  try {
    messenger?.send(MSG_PROACTIVE_CLEAR_FOCUS_BEFORE_PASTEBOARD_PERMISSION, '');
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e);
    ComposeLogger.w(TAG, `requestPasteboardPermissionIfNeeded: proactiveClearFocus send failed: ${msg}`);
  }
  try {
    const atManager = abilityAccessCtrl.createAtManager();
    const permissions: Permissions[] = [READ_PASTEBOARD_PERMISSION];
    atManager.requestPermissionsFromUser(ctx, permissions).then((result: PermissionRequestResult) => {
      const authResults: number[] = result.authResults ?? [];
      if (authResults.length > 0 &&
        authResults.some((value) => value !== abilityAccessCtrl.GrantStatus.PERMISSION_GRANTED)) {
        pasteboardPermissionUserDenied = true;
        ComposeLogger.d(TAG, 'requestPasteboardPermissionIfNeeded: user denied, suppress further requests');
      } else {
        ComposeLogger.d(TAG, 'requestPasteboardPermissionIfNeeded: permission request completed');
      }
    }).catch((e: Object) => {
      const msg = e instanceof Error ? e.message : String(e);
      ComposeLogger.w(TAG, `requestPasteboardPermissionIfNeeded: request failed: ${msg}`);
    });
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e);
    ComposeLogger.w(TAG, `requestPasteboardPermissionIfNeeded: ${msg}`);
  }
}

function readSystemPasteboardPlainText(): string | null {
  try {
    const systemPasteboard = pasteboard.getSystemPasteboard();
    if (!systemPasteboard.hasDataSync()) {
      return null;
    }
    const pasteData = systemPasteboard.getDataSync();
    if (pasteData && pasteData.hasMimeType(pasteboard.MIMETYPE_TEXT_PLAIN)) {
      const text = pasteData.getPrimaryText();
      return text ? text.toString() : null;
    }
    if (pasteData && pasteData.getRecordCount() > 0) {
      const record = pasteData.getRecord(0);
      const text = record.toPlainText();
      return text ? text.toString() : null;
    }
    return null;
  } catch (err) {
    const errMsg = err instanceof Error ? err.message : String(err);
    ComposeLogger.e(TAG, `readSystemPasteboardPlainText: ${errMsg}`);
    return null;
  }
}

/**
 * Read clipboard text: request permission only when declared; always try system pasteboard
 * (Hypium/automation writes externally), then fall back to in-process cache.
 */
function getClipboardPlainTextWithFallback(
  ctx: common.UIAbilityContext | undefined,
  messenger?: Messenger | null,
): string | null {
  if (isPasteboardReadPermissionDeclared()) {
    requestPasteboardPermissionIfNeeded(ctx, messenger);
  }
  const systemText = readSystemPasteboardPlainText();
  if (systemText !== null && systemText.length > 0) {
    inProcessClipboardCache = systemText;
    return systemText;
  }
  return inProcessClipboardCache.length > 0 ? inProcessClipboardCache : null;
}

/**
 * Locale and string provider object type for Kotlin NAPI layer.
 * ArkTS does not support globalThis; this object is passed to Native via registerLocaleAndStringProvider().
 */
export interface LocaleAndStringProvider {
  __locale_getLanguage: () => string;
  __locale_getScript: () => string;
  __locale_getRegion: () => string;
  __locale_getLanguageTag: () => string;
  __locale_refreshSystemLocale: () => void;
  __locale_getApplicationLanguageTag: () => string;
  __locale_setApplicationLanguageTag: (languageTag: string) => void;
  __locale_getPreferredLanguages: () => ParsedLocaleInfo[];
  __locale_isRtl: () => boolean;
  __locale_parseLanguageTag: (languageTag: string) => ParsedLocaleInfo;
  __string_toUpperCase: (str: string, localeIdentifier: string) => string;
  __string_toLowerCase: (str: string, localeIdentifier: string) => string;
  __string_capitalize: (str: string, localeIdentifier: string) => string;
  __string_decapitalize: (str: string, localeIdentifier: string) => string;
  // Clipboard (no context required)
  __global_clipboard_setText: (text: string) => void;
  __global_clipboard_getText: () => string | null;
  __global_clipboard_hasText: () => boolean;
  // URI and system theme (use no-op when context not provided)
  __global_openUri: (uri: string) => void;
  __global_getSystemTheme: () => number;
  // Display density and color mode (for Compose resources / OhosNapiTextPlatformProvider)
  __display_getDensity: () => string;
  /** "0" = dark, "1" = light, "-1" = not set */
  __theme_getColorMode: () => string;
  // Date/calendar (aligned with iOS: firstDayOfWeek, weekdayNames, format, short pattern, is24h)
  __date_firstDayOfWeek: (localeTag: string) => number;
  __date_weekdayNames: (localeTag: string) => WeekdayNamesResult;
  __date_format: (utcMillis: number, pattern: string, localeTag: string) => string;
  __date_formatSkeleton: (utcMillis: number, skeleton: string, localeTag: string) => string;
  __date_getShortDatePattern: (localeTag: string) => string;
  __date_is24HourFormat: (localeTag: string) => boolean;
}

/**
 * Weekday names: Monday..Sunday, [full, short] per day (aligned with iOS standaloneWeekdaySymbols order).
 */
export interface WeekdayNamesResult {
  full: string[];
  short: string[];
}

/**
 * System locale reads the provider depends on. Injectable so Hypium Local Tests can drive
 * the follow-system / preferred-language-list paths deterministically; production callers
 * never pass it and the real i18n module is used. An omitted optional member means the
 * system API is absent (same meaning as the previous runtime typeof guards).
 */
export interface LocaleSystemReads {
  getAppPreferredLanguage?: () => string;
  getPreferredLanguageList?: () => string[];
  getSystemRegion?: () => string;
  getSystemLocale: () => string;
  getSystemLocaleInstance: () => Intl.Locale | null;
}

/** LocalizationKit i18n date APIs require intl.Locale, not a tag string or ECMAScript Intl.Locale. */
function toKitLocale(localeTag: string): intl.Locale {
  return new intl.Locale(localeTag || 'zh-CN');
}

function skeletonHasTime(skeleton: string): boolean {
  return /[Hhjmksa]/.test(skeleton);
}

/**
 * Date-only skeletons format a local Date whose Y-M-D is the UTC civil day.
 * ArkUI i18n formatters have no timezone argument, so a UTC midnight would
 * fall on the previous local day west of UTC. Noon avoids a midnight DST gap.
 * Time skeletons keep the original instant so the clock stays in the system zone.
 */
function dateForSkeleton(utcMillis: number, skeleton: string): Date {
  if (skeletonHasTime(skeleton)) {
    return new Date(utcMillis);
  }
  const instant = new Date(utcMillis);
  return new Date(instant.getUTCFullYear(), instant.getUTCMonth(), instant.getUTCDate(), 12, 0, 0);
}

/**
 * Intl fallback when getSimpleDateTimeFormatBySkeleton is unavailable (e.g. API 17).
 * dateStyle 'short' is M/d/yy for en-US (3/15/24). yMd must keep a 4-digit year, matching
 * the API 26 skeleton result 3/15/2024.
 */
export function skeletonToIntlOptions(skeleton: string): Intl.DateTimeFormatOptions {
  const hasTime = skeletonHasTime(skeleton);
  const hasDate = /[yYuUMdD]/.test(skeleton);
  const opts: Intl.DateTimeFormatOptions = {};
  if (hasTime && !hasDate) {
    opts.timeStyle = 'short';
  } else if (skeleton === 'yMd') {
    return { year: 'numeric', month: 'numeric', day: 'numeric' };
  } else {
    opts.dateStyle = 'short';
  }
  return opts;
}

function isUyghurLocale(localeTag: string): boolean {
  const lang = (localeTag || '').split('-')[0]?.toLowerCase();
  return lang === 'ug';
}

/** ug-CN yMd is d/M/y from API 24. Earlier releases return M/d/y and do not throw. */
const UYGHUR_YMD_CORRECT_SKELETON_API = 24;

function needsUyghurYmdOverride(skeleton: string, localeTag: string): boolean {
  return skeleton === 'yMd' && isUyghurLocale(localeTag) &&
    deviceInfo.sdkApiVersion < UYGHUR_YMD_CORRECT_SKELETON_API;
}

/** First numeric field is the month, e.g. 3/15/2024 for UTC 2024-03-15. */
export function uyghurYmdIsMonthFirst(formatted: string, utcMillis: number): boolean {
  const date = new Date(utcMillis);
  const day = date.getUTCDate();
  const month = date.getUTCMonth() + 1;
  if (day === month) {
    return false;
  }
  const match = formatted.match(/\d+/);
  if (match == null || match.length === 0) {
    return false;
  }
  const first = parseInt(match[0], 10);
  return first === month && first !== day;
}

/** API 26 i18n skeleton golden for ug-CN (API 17 has no i18n date formatters). */
function formatUyghurSkeletonManual(utcMillis: number, skeleton: string): string | null {
  const date = new Date(utcMillis);
  if (skeleton === 'yMd') {
    // API 26: getSimpleDateTimeFormatBySkeleton('yMd') → 15/3/2024
    return `${date.getUTCDate()}/${date.getUTCMonth() + 1}/${date.getUTCFullYear()}`;
  }
  if (skeleton === 'jm') {
    // API 26: getSimpleDateTimeFormatBySkeleton('jm') → 8:00 چ ب
    const hours = date.getHours();
    const minutes = date.getMinutes();
    const h12 = hours % 12 || 12;
    const mm = minutes < 10 ? `0${minutes}` : `${minutes}`;
    const marker = hours < 12 ? 'چ ب' : 'چ ك';
    return `${h12}:${mm} ${marker}`;
  }
  return null;
}

/**
 * ug-CN yMd decision shared by the formatter and Hypium tests.
 * Below API 24 a month-first result is rewritten to d/M/y. When the day and the month are the
 * same number, or the text has no digits, the system result is kept.
 */
export function uyghurYmdOrderForApi(
  patternResult: string,
  utcMillis: number,
  sdkApiVersion: number,
): string {
  if (sdkApiVersion < UYGHUR_YMD_CORRECT_SKELETON_API &&
    uyghurYmdIsMonthFirst(patternResult, utcMillis)) {
    const manual = formatUyghurSkeletonManual(utcMillis, 'yMd');
    return manual != null ? manual : patternResult;
  }
  return patternResult;
}

/**
 * ug-CN only: when skeleton API is unavailable, throws, or (below API 24) returns
 * month-first yMd. Prefer i18n pattern, then manual golden aligned with API 24+.
 *
 * Below API 24, ByPattern('d/M/y') throws and leaves a SimpleDateTimeFormat that
 * crashes in NAPI finalize, so yMd goes straight to the manual golden.
 */
function formatUyghurSkeletonFallback(utcMillis: number, skeleton: string, localeTag: string): string | null {
  if (!isUyghurLocale(localeTag)) {
    return null;
  }
  const kitLocale = toKitLocale(localeTag);
  const date = dateForSkeleton(utcMillis, skeleton);
  if (needsUyghurYmdOverride(skeleton, localeTag)) {
    return formatUyghurSkeletonManual(utcMillis, skeleton);
  }
  if (typeof i18n.getSimpleDateTimeFormatByPattern === 'function') {
    try {
      if (skeleton === 'yMd') {
        const formatted = i18n.getSimpleDateTimeFormatByPattern('d/M/y', kitLocale).format(date);
        return uyghurYmdOrderForApi(formatted, utcMillis, deviceInfo.sdkApiVersion);
      }
      if (skeleton === 'jm') {
        return i18n.getSimpleDateTimeFormatByPattern('h:mm a', kitLocale).format(date);
      }
    } catch (_e) {
      // fall through to manual golden
    }
  }
  return formatUyghurSkeletonManual(utcMillis, skeleton);
}

/**
 * Initialize and return the Locale and string provider object.
 * Does not use globalThis (ArkTS compliant). Caller must pass the returned
 * object to controller.registerLocaleAndStringProvider(provider) after init().
 */
export function initLocaleAndStringProviders(
  context?: common.UIAbilityContext,
  messenger?: Messenger | null,
  systemReads?: LocaleSystemReads,
): LocaleAndStringProvider {
  // Get system locale information
  let systemLocale: Intl.Locale | null = null

  // Test seam: presence is fixed per boot, so the typeof checks run once here.
  const appPreferredLanguageRead: (() => string) | undefined = systemReads !== undefined
    ? systemReads.getAppPreferredLanguage
    : (typeof i18n.System.getAppPreferredLanguage === 'function'
      ? (): string => i18n.System.getAppPreferredLanguage()
      : undefined);
  const preferredLanguageListRead: (() => string[]) | undefined = systemReads !== undefined
    ? systemReads.getPreferredLanguageList
    : (typeof i18n.System.getPreferredLanguageList === 'function'
      ? (): string[] => i18n.System.getPreferredLanguageList()
      : undefined);
  const systemRegionRead: (() => string) | undefined = systemReads !== undefined
    ? systemReads.getSystemRegion
    : (typeof i18n.System.getSystemRegion === 'function'
      ? (): string => i18n.System.getSystemRegion()
      : undefined);
  const systemLocaleRead: () => string = systemReads !== undefined
    ? systemReads.getSystemLocale
    : (): string => i18n.getSystemLocale();
  const systemLocaleInstanceRead: () => Intl.Locale | null = systemReads !== undefined
    ? systemReads.getSystemLocaleInstance
    : (): Intl.Locale | null => i18n.System.getSystemLocaleInstance();

  /** HarmonyOS uses "default" (not empty string) to clear app preferred language. */
  const isFollowSystemAppLanguage = (appLang: string): boolean =>
    !appLang || appLang.length === 0 || appLang.toLowerCase() === 'default';

  const readAppPreferredLanguageTag = (): string => {
    try {
      if (appPreferredLanguageRead !== undefined) {
        const appLang = appPreferredLanguageRead();
        if (!isFollowSystemAppLanguage(appLang)) {
          // The docs don't specify what getAppPreferredLanguage (available since API 9)
          // returns when the app follows the system. Observed on device: instead of
          // 'default' it may return a system-derived tag (e.g. 'en-Latn'). Matching the
          // system locale means the app never pinned a language, so keep using the
          // system preferred language list (which carries the region).
          const systemDerived = convertLocaleIdentifierToLanguageTag(systemLocaleRead() || '');
          if (systemDerived && appLang.toLowerCase() === systemDerived.toLowerCase()) {
            return '';
          }
          return convertLocaleIdentifierToLanguageTag(appLang);
        }
      }
    } catch (e) {
      const msg = e instanceof Error ? e.message : String(e);
      ComposeLogger.w(TAG, `readAppPreferredLanguageTag failed: ${msg}, fallback=empty`);
    }
    return '';
  };

  /**
   * The preferred-language entry's own region is only the language-variant default (adding
   * "English" on HarmonyOS yields en-US), not the user's "country/region" setting: language
   * English + region United Kingdom must resolve to en-GB. Keep the entry's language/script
   * and re-derive the region from the system region setting; keep the entry as is when the
   * setting is unavailable (older API levels / test doubles without the read).
   */
  const synthesizeTagWithSystemRegion = (tag: string): string => {
    try {
      if (systemRegionRead !== undefined) {
        const sysRegion = systemRegionRead();
        if (sysRegion) {
          const parsed = new Intl.Locale(tag);
          let composed = parsed.language;
          if (parsed.script) {
            composed += `-${parsed.script}`;
          }
          return `${composed}-${sysRegion}`;
        }
      }
    } catch (e) {
      ComposeLogger.w(TAG, `synthesizeTagWithSystemRegion failed for ${tag} - ${e}`);
    }
    return tag;
  };

  const readSystemLanguageTag = (): string => {
    // System language comes from the preferred language list (the same source 1.9.2 used for
    // getPreferredLanguages): entries carry a region (en -> en-US). The system locale
    // (language + region settings) may have none (en -> en-Latn), which loses the region.
    // The entry's own region is replaced by the system region setting (see
    // synthesizeTagWithSystemRegion): en-US in the list + region United Kingdom resolves
    // to en-GB instead of the entry's default US.
    try {
      if (preferredLanguageListRead !== undefined) {
        const languages = preferredLanguageListRead();
        if (languages && languages.length > 0 && languages[0]) {
          return synthesizeTagWithSystemRegion(languages[0]);
        }
      }
    } catch (e) {
      ComposeLogger.w(TAG, `readSystemLanguageTag: getPreferredLanguageList failed - ${e}`);
    }
    try {
      if (systemLocale) {
        return systemLocale.toString() || 'zh-CN';
      }
      return systemLocaleRead() || 'zh-CN';
    } catch (e) {
      ComposeLogger.w(TAG, '__locale_getLanguageTag failed, using default value');
      return 'zh-CN';
    }
  };

  const getEffectiveLanguageTag = (): string => {
    const appTag = readAppPreferredLanguageTag();
    if (appTag.length > 0) {
      return appTag;
    }
    return readSystemLanguageTag();
  };

  const refreshEffectiveLocale = (): void => {
    try {
      systemLocale = new Intl.Locale(getEffectiveLanguageTag());
    } catch (e) {
      ComposeLogger.w(TAG, `refreshEffectiveLocale failed: ${JSON.stringify(e)}`);
      try {
        systemLocale = i18n.System.getSystemLocaleInstance();
      } catch (fallbackError) {
        ComposeLogger.w(TAG, '__locale_refreshSystemLocale failed, keeping cached locale');
      }
    }
  };

  try {
    systemLocale = systemLocaleInstanceRead()
  } catch (e) {
    ComposeLogger.w(TAG, `Failed to get system locale, using default value: ${JSON.stringify(e)}`)
    try {
      systemLocale = new Intl.Locale('zh-CN')
    } catch (fallbackError) {
      const msg = fallbackError instanceof Error ? fallbackError.message : String(fallbackError);
      ComposeLogger.w(TAG, `Failed to create default zh-CN locale: ${msg}, fallback=null`);
      systemLocale = null
    }
  }
  refreshEffectiveLocale();

  const provider: LocaleAndStringProvider = {
    __locale_getLanguage: (): string => {
      try {
        if (systemLocale && systemLocale.language) {
          return systemLocale.language || 'zh'
        }
        const locale = i18n.getSystemLocale()
        const parts = locale.split('-')
        return parts[0] || 'zh'
      } catch (e) {
        ComposeLogger.w(TAG, '__locale_getLanguage failed, using default value')
        return 'zh'
      }
    },

    __locale_getScript: (): string => {
      try {
        if (systemLocale && systemLocale.script) {
          return systemLocale.script || ''
        }
        return ''
      } catch (e) {
        ComposeLogger.w(TAG, '__locale_getScript failed, using default value')
        return ''
      }
    },

    __locale_getRegion: (): string => {
      try {
        if (systemLocale && systemLocale.region) {
          return systemLocale.region || 'CN'
        }
        // Prefer the system "country/region" setting for the region fallback; the old
        // split('-')[1] mistook script codes (Latn/Hans) for the region.
        if (systemRegionRead !== undefined) {
          const sysRegion = systemRegionRead()
          if (sysRegion) {
            return sysRegion
          }
        }
        const locale = systemLocaleRead()
        const parts = locale.split('-')
        if (parts.length >= 2) {
          return parts[1] || 'CN'
        }
        return 'CN'
      } catch (e) {
        ComposeLogger.w(TAG, '__locale_getRegion failed, using default value')
        return 'CN'
      }
    },

    __locale_getLanguageTag: (): string => {
      return getEffectiveLanguageTag();
    },

    __locale_refreshSystemLocale: (): void => {
      try {
        systemLocale = i18n.System.getSystemLocaleInstance()
      } catch (e) {
        ComposeLogger.w(TAG, '__locale_refreshSystemLocale failed, keeping cached locale')
      }
      refreshEffectiveLocale();
    },

    __locale_getApplicationLanguageTag: (): string => {
      return readAppPreferredLanguageTag();
    },

    __locale_setApplicationLanguageTag: (languageTag: string): void => {
      try {
        if (typeof i18n.System.setAppPreferredLanguage !== 'function') {
          ComposeLogger.w(TAG, '__locale_setApplicationLanguageTag: setAppPreferredLanguage unavailable');
        } else if (isFollowSystemAppLanguage(languageTag)) {
          let sys = '';
          try {
            sys = convertLocaleIdentifierToLanguageTag(i18n.getSystemLocale() || '');
          } catch (e) {
            ComposeLogger.w(TAG, `getSystemLocale for HAR rematch failed: ${JSON.stringify(e)}`);
          }
          if (!isFollowSystemAppLanguage(sys)) {
            i18n.System.setAppPreferredLanguage(sys);
          }
          i18n.System.setAppPreferredLanguage('default');
          try {
            systemLocale = i18n.System.getSystemLocaleInstance();
          } catch (e) {
            ComposeLogger.w(TAG, `reset systemLocale after follow-system failed: ${JSON.stringify(e)}`);
          }
        } else {
          i18n.System.setAppPreferredLanguage(languageTag);
        }
        refreshEffectiveLocale();
        messenger?.send('compose.ui:Density.onConfigurationUpdate', '');
      } catch (e) {
        ComposeLogger.w(TAG, `__locale_setApplicationLanguageTag failed: ${JSON.stringify(e)}`);
      }
    },

    __locale_getPreferredLanguages: (): ParsedLocaleInfo[] => {
      try {
        if (typeof i18n.System.getPreferredLanguageList === 'function') {
          const languages = i18n.System.getPreferredLanguageList()
          if (languages && languages.length > 0) {
            const parsedLocales: ParsedLocaleInfo[] = languages.map((languageTag: string) => {
              try {
                const _is_rtl = typeof i18n.isRTL === 'function' ? i18n.isRTL(languageTag) : false
                const locale: Intl.Locale = new Intl.Locale(languageTag)
                const _language = locale.language || 'zh'
                const _script = locale.script || ''
                const _region = locale.region || 'CN'
                return {
                  languageTag: languageTag,
                  language: _language,
                  script: _script,
                  region: _region,
                  isRtl: _is_rtl
                } as ParsedLocaleInfo
              } catch (e) {
                ComposeLogger.w(TAG, `Failed to parse language tag: ${languageTag}, using default value`)
                return {
                  languageTag: languageTag,
                  language: 'zh',
                  script: '',
                  region: 'CN',
                  isRtl: false
                } as ParsedLocaleInfo
              }
            })
            return parsedLocales
          }
          ComposeLogger.w(TAG, '__locale_getPreferredLanguages: empty language list, fallback=single locale');
        } else {
          ComposeLogger.w(TAG, '__locale_getPreferredLanguages: getPreferredLanguageList unavailable, fallback=single locale');
        }
        const languageTag = systemLocale
          ? systemLocale.toString()
          : (i18n.getSystemLocale() || 'zh-CN')
        try {
          const _is_rtl = typeof i18n.isRTL === 'function' ? i18n.isRTL(languageTag) : false
          const locale: Intl.Locale = new Intl.Locale(languageTag)
          const _language = locale.language || 'zh'
          const _script = locale.script || ''
          const _region = locale.region || 'CN'
          return [{
            languageTag: languageTag,
            language: _language,
            script: _script,
            region: _region,
            isRtl: _is_rtl
          } as ParsedLocaleInfo]
        } catch (e) {
          ComposeLogger.w(TAG, `Failed to parse language tag: ${languageTag}, using default value`)
          return [{
            languageTag: languageTag,
            language: 'zh',
            script: '',
            region: 'CN',
            isRtl: false
          } as ParsedLocaleInfo]
        }
      } catch (e) {
        ComposeLogger.w(TAG, `__locale_getPreferredLanguages failed, using default value: ${JSON.stringify(e)}`)
        return [{
          languageTag: 'zh-CN',
          language: 'zh',
          script: '',
          region: 'CN',
          isRtl: false
        } as ParsedLocaleInfo]
      }
    },

    __locale_isRtl: (): boolean => {
      try {
        if (typeof i18n.isRTL === 'function') {
          const localeTag = systemLocale
            ? systemLocale.toString()
            : (i18n.getSystemLocale() || 'zh-CN')
          return i18n.isRTL(localeTag)
        }
        ComposeLogger.w(TAG, '__locale_isRtl: i18n.isRTL unavailable, fallback=hardcoded rtl language list');
        const language = systemLocale
          ? (systemLocale.language || '').toLowerCase()
          : (i18n.getSystemLocale() || '').split('-')[0].toLowerCase()
        const rtlLanguages = ['ar', 'he', 'fa', 'ur', 'yi', 'ji']
        return rtlLanguages.includes(language)
      } catch (e) {
        ComposeLogger.w(TAG, `__locale_isRtl failed, using default value: ${JSON.stringify(e)}`)
        return false
      }
    },

    __locale_parseLanguageTag: (languageTag: string): ParsedLocaleInfo => {
      if (!languageTag) {
        ComposeLogger.w(TAG, '__locale_parseLanguageTag: empty languageTag, fallback=zh-CN');
        return {
          languageTag: 'zh-CN',
          language: 'zh',
          script: '',
          region: 'CN',
          isRtl: false
        }
      }
      try {
        const _is_rtl = typeof i18n.isRTL === 'function' ? i18n.isRTL(languageTag) : false
        const locale: Intl.Locale = new Intl.Locale(languageTag)
        const _language = locale.language || 'zh'
        const _script = locale.script || ''
        const _region = locale.region || 'CN'
        return {
          languageTag: languageTag,
          language: _language,
          script: _script,
          region: _region,
          isRtl: _is_rtl
        }
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        ComposeLogger.w(TAG, `__locale_parseLanguageTag failed tag=${languageTag} error=${msg}, fallback=zh-CN defaults`);
        return {
          languageTag: languageTag,
          language: 'zh',
          script: '',
          region: 'CN',
          isRtl: false
        }
      }
    },

    __string_toUpperCase: (str: string, localeIdentifier: string): string => {
      if (!str) return str
      try {
        const localeTag = convertLocaleIdentifierToLanguageTag(localeIdentifier || 'zh_CN')
        if (typeof str.toLocaleUpperCase === 'function') {
          return str.toLocaleUpperCase(localeTag)
        }
        ComposeLogger.w(TAG, `__string_toUpperCase: toLocaleUpperCase unavailable locale=${localeTag}, fallback=ASCII upper`);
      } catch (e) {
        ComposeLogger.w(TAG, `__string_toUpperCase failed, using fallback: ${JSON.stringify(e)}`)
      }
      return str.toUpperCase()
    },

    __string_toLowerCase: (str: string, localeIdentifier: string): string => {
      if (!str) return str
      try {
        const localeTag = convertLocaleIdentifierToLanguageTag(localeIdentifier || 'zh_CN')
        if (typeof str.toLocaleLowerCase === 'function') {
          return str.toLocaleLowerCase(localeTag)
        }
        ComposeLogger.w(TAG, `__string_toLowerCase: toLocaleLowerCase unavailable locale=${localeTag}, fallback=ASCII lower`);
      } catch (e) {
        ComposeLogger.w(TAG, `__string_toLowerCase failed, using fallback: ${JSON.stringify(e)}`)
      }
      return str.toLowerCase()
    },

    __string_capitalize: (str: string, localeIdentifier: string): string => {
      if (!str) return str
      try {
        const localeTag = convertLocaleIdentifierToLanguageTag(localeIdentifier || 'zh_CN')
        const firstChar = str.charAt(0)
        const rest = str.slice(1)
        if (typeof str.toLocaleUpperCase === 'function' && typeof str.toLocaleLowerCase === 'function') {
          const firstCharUpper = firstChar.toLocaleUpperCase(localeTag)
          const restLower = rest ? rest.toLocaleLowerCase(localeTag) : ''
          return firstCharUpper + restLower
        }
        ComposeLogger.w(TAG, `__string_capitalize: locale case methods unavailable locale=${localeTag}, fallback=ASCII capitalize`);
      } catch (e) {
        ComposeLogger.w(TAG, `__string_capitalize failed, using fallback: ${JSON.stringify(e)}`)
      }
      return str.charAt(0).toUpperCase() + str.slice(1).toLowerCase()
    },

    __string_decapitalize: (str: string, localeIdentifier: string): string => {
      if (!str) return str
      try {
        const localeTag = convertLocaleIdentifierToLanguageTag(localeIdentifier || 'zh_CN')
        const firstChar = str.charAt(0)
        const rest = str.slice(1)
        if (typeof str.toLocaleLowerCase === 'function') {
          return firstChar.toLocaleLowerCase(localeTag) + rest
        }
        ComposeLogger.w(TAG, `__string_decapitalize: toLocaleLowerCase unavailable locale=${localeTag}, fallback=ASCII decapitalize`);
      } catch (e) {
        ComposeLogger.w(TAG, `__string_decapitalize failed, using fallback: ${JSON.stringify(e)}`)
      }
      return str.charAt(0).toLowerCase() + str.slice(1)
    },

    __global_clipboard_setText: (text: string): void => {
      inProcessClipboardCache = text;
      try {
        const systemPasteboard = pasteboard.getSystemPasteboard();
        const pasteData = pasteboard.createData(pasteboard.MIMETYPE_TEXT_PLAIN, text);
        systemPasteboard.setDataSync(pasteData);
      } catch (err) {
        const errMsg = err instanceof Error ? err.message : String(err);
        ComposeLogger.e(TAG, `__global_clipboard_setText: Error setting clipboard text: ${errMsg}`);
      }
    },

    __global_clipboard_getText: (): string | null => {
      return getClipboardPlainTextWithFallback(context, messenger);
    },

    __global_clipboard_hasText: (): boolean => {
      const text = getClipboardPlainTextWithFallback(context, messenger);
      return text !== null && text.length > 0;
    },

    __global_openUri: (uri: string): void => {
      if (!context) {
        ComposeLogger.w(TAG, '__global_openUri: No context, cannot open URI');
        return;
      }
      try {
        const want: Want = {
          uri: uri,
        };
        context.startAbility(want).then(() => {
          ComposeLogger.i(TAG, `__global_openUri: Successfully opened URI: ${uri}`);
        }).catch((err: Error) => {
          ComposeLogger.e(TAG, `__global_openUri: Failed to open URI: ${uri}, error: ${err.message}`);
        });
      } catch (err) {
        const errMsg = err instanceof Error ? err.message : String(err);
        ComposeLogger.e(TAG, `__global_openUri: Error opening URI: ${uri}, error: ${errMsg}`);
      }
    },

    __global_getSystemTheme: (): number => {
      if (!context) {
        ComposeLogger.w(TAG, '__global_getSystemTheme: no context, fallback=UNKNOWN(0)');
        return 0; // UNKNOWN
      }
      try {
        const uiConfig = context.config;
        const rawMode: number | undefined = uiConfig.colorMode;
        const colorMode: number = (rawMode !== undefined && rawMode !== null)
          ? rawMode
          : ConfigurationConstant.ColorMode.COLOR_MODE_NOT_SET;
        if (colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_DARK) {
          return 2; // DARK
        } else if (colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_LIGHT) {
          return 1; // LIGHT
        } else {
          return 0; // UNKNOWN
        }
      } catch (err) {
        const errMsg = err instanceof Error ? err.message : String(err);
        ComposeLogger.e(TAG, `__global_getSystemTheme: Error getting system theme: ${errMsg}`);
        return 0; // UNKNOWN
      }
    },

    __display_getDensity: (): string => {
      try {
        const density = vp2px(1);
        if (density <= 0) {
          ComposeLogger.w(TAG, `__display_getDensity: invalid density=${density}, fallback=1`);
        }
        return density > 0 ? density.toString() : '1';
      } catch (err) {
        const errMsg = err instanceof Error ? err.message : String(err);
        ComposeLogger.e(TAG, `__display_getDensity: Error getting density: ${errMsg}`);
        return '1';
      }
    },

    __theme_getColorMode: (): string => {
      if (!context) {
        ComposeLogger.w(TAG, '__theme_getColorMode: no context, fallback=-1');
        return '-1';
      }
      try {
        const uiConfig = context.config;
        const rawMode: number | undefined = uiConfig.colorMode;
        const colorMode: number = (rawMode !== undefined && rawMode !== null)
          ? rawMode
          : ConfigurationConstant.ColorMode.COLOR_MODE_NOT_SET;
        if (colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_DARK) {
          return '0';
        } else if (colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_LIGHT) {
          return '1';
        } else {
          return '-1';
        }
      } catch (err) {
        const errMsg = err instanceof Error ? err.message : String(err);
        ComposeLogger.e(TAG, `__theme_getColorMode: Error getting color mode: ${errMsg}`);
        return '-1';
      }
    },

    __date_firstDayOfWeek: (localeTag: string): number => {
      try {
        if (typeof i18n.getCalendar === 'function') {
          const calendar = i18n.getCalendar(localeTag || 'zh-CN', 'gregory');
          if (calendar && typeof calendar.getFirstDayOfWeek === 'function') {
            const raw = calendar.getFirstDayOfWeek();
            const v = (raw - 1);
            return (v > 0 ? v : 7);
          }
          ComposeLogger.w(TAG, `__date_firstDayOfWeek: getFirstDayOfWeek unavailable locale=${localeTag}, fallback=regionTable`);
        } else {
          ComposeLogger.w(TAG, `__date_firstDayOfWeek: i18n.getCalendar unavailable locale=${localeTag}, fallback=regionTable`);
        }
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        ComposeLogger.w(TAG, `__date_firstDayOfWeek failed locale=${localeTag} error=${msg}, fallback=regionTable`);
      }
      const region = (localeTag || 'zh-CN').split('-').pop()?.toUpperCase() || 'CN';
      const sundayFirst = ['US', 'IN', 'JP', 'KR', 'TW', 'TH', 'SG', 'PH', 'EG', 'SA', 'AE', 'IL'].includes(region);
      return sundayFirst ? 7 : 1;
    },

    __date_weekdayNames: (localeTag: string): WeekdayNamesResult => {
      const full: string[] = [];
      const short: string[] = [];
      try {
        const loc = localeTag || 'zh-CN';
        const dfLong = new Intl.DateTimeFormat(loc, { weekday: 'long', timeZone: 'UTC' });
        const dfNarrow = new Intl.DateTimeFormat(loc, { weekday: 'narrow', timeZone: 'UTC' });
        for (let d = 1; d <= 7; d++) {
          const date = new Date(Date.UTC(2024, 0, d));
          full.push(dfLong.format(date));
          short.push(dfNarrow.format(date));
        }
        return { full, short };
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        ComposeLogger.w(TAG, `__date_weekdayNames failed locale=${localeTag} error=${msg}, fallback=English defaults`);
        return {
          full: ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'],
          short: ['M', 'T', 'W', 'T', 'F', 'S', 'S']
        };
      }
    },

    __date_format: (utcMillis: number, pattern: string, localeTag: string): string => {
      try {
        if (typeof i18n.getSimpleDateTimeFormatByPattern === 'function') {
          const formatter = i18n.getSimpleDateTimeFormatByPattern(pattern, toKitLocale(localeTag));
          const date = new Date(utcMillis);
          return formatter.format(date);
        }
        ComposeLogger.w(TAG, `__date_format: getSimpleDateTimeFormatByPattern unavailable locale=${localeTag}, fallback=Intl`);
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        ComposeLogger.w(TAG, `__date_format i18n failed locale=${localeTag} pattern=${pattern} error=${msg}, fallback=Intl`);
      }
      try {
        const date = new Date(utcMillis);
        const opts: Intl.DateTimeFormatOptions = { timeZone: 'UTC' };
        if (pattern.includes('y')) opts.year = pattern.includes('yyyy') ? 'numeric' : '2-digit';
        if (pattern.includes('M')) opts.month = pattern.includes('MM') ? '2-digit' : 'numeric';
        if (pattern.includes('d')) opts.day = pattern.includes('dd') ? '2-digit' : 'numeric';
        return new Intl.DateTimeFormat(localeTag || 'zh-CN', opts).format(date);
      } catch (e2) {
        const msg = e2 instanceof Error ? e2.message : String(e2);
        ComposeLogger.w(TAG, `__date_format Intl failed locale=${localeTag} pattern=${pattern} error=${msg}, fallback=utcMillis string`);
        return String(utcMillis);
      }
    },

    __date_formatSkeleton: (utcMillis: number, skeleton: string, localeTag: string): string => {
      const date = dateForSkeleton(utcMillis, skeleton);
      if (needsUyghurYmdOverride(skeleton, localeTag)) {
        const ugFormatted = formatUyghurSkeletonFallback(utcMillis, skeleton, localeTag);
        if (ugFormatted != null) {
          return ugFormatted;
        }
      }
      try {
        if (typeof i18n.getSimpleDateTimeFormatBySkeleton === 'function') {
          const formatter = i18n.getSimpleDateTimeFormatBySkeleton(skeleton, toKitLocale(localeTag));
          return formatter.format(date);
        }
        ComposeLogger.w(TAG, `__date_formatSkeleton: getSimpleDateTimeFormatBySkeleton unavailable locale=${localeTag}, fallback=Intl`);
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        ComposeLogger.w(TAG, `__date_formatSkeleton i18n failed locale=${localeTag} skeleton=${skeleton} error=${msg}, fallback=Intl`);
      }
      const ugFormatted = formatUyghurSkeletonFallback(utcMillis, skeleton, localeTag);
      if (ugFormatted != null) {
        return ugFormatted;
      }
      try {
        return new Intl.DateTimeFormat(localeTag || 'zh-CN', skeletonToIntlOptions(skeleton)).format(date);
      } catch (e2) {
        const msg = e2 instanceof Error ? e2.message : String(e2);
        ComposeLogger.w(TAG, `__date_formatSkeleton Intl failed locale=${localeTag} skeleton=${skeleton} error=${msg}, fallback=utcMillis string`);
        return String(utcMillis);
      }
    },

    __date_getShortDatePattern: (localeTag: string): string => {
      try {
        if (typeof i18n.getSimpleDateTimeFormatBySkeleton === 'function') {
          const formatter = i18n.getSimpleDateTimeFormatBySkeleton('yMd', toKitLocale(localeTag));
          const sample = formatter.format(new Date(2024, 0, 2));
          if (sample.includes('/')) {
            return 'yyyy/MM/dd';
          }
          if (sample.includes('-')) {
            return 'yyyy-MM-dd';
          }
          if (sample.includes('.')) {
            return 'yyyy.MM.dd';
          }
          ComposeLogger.w(TAG, `__date_getShortDatePattern: unrecognized sample=${sample} locale=${localeTag}, fallback=regionTable`);
        } else {
          ComposeLogger.w(TAG, `__date_getShortDatePattern: getSimpleDateTimeFormatBySkeleton unavailable locale=${localeTag}, fallback=regionTable`);
        }
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        ComposeLogger.w(TAG, `__date_getShortDatePattern failed locale=${localeTag} error=${msg}, fallback=regionTable`);
      }
      const region = (localeTag || 'zh-CN').split('-').pop()?.toUpperCase() || 'CN';
      if (['US', 'PH', 'FM', 'GU', 'VI'].includes(region)) return 'MM/dd/yyyy';
      if (['CN', 'JP', 'KR', 'TW'].includes(region)) return 'yyyy/MM/dd';
      if (['DE', 'FR', 'IN', 'GB', 'BR'].includes(region)) return 'dd/MM/yyyy';
      return 'yyyy-MM-dd';
    },

    __date_is24HourFormat: (localeTag: string): boolean => {
      try {
        if (typeof i18n.System.is24HourClock === 'function') {
          return i18n.System.is24HourClock();
        }
        ComposeLogger.w(TAG, `__date_is24HourFormat: i18n.System.is24HourClock unavailable locale=${localeTag}, fallback=Intl`);
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        ComposeLogger.w(TAG, `__date_is24HourFormat is24HourClock failed locale=${localeTag} error=${msg}, fallback=Intl`);
      }
      try {
        const tag = localeTag || 'zh-CN';
        const dtf = new Intl.DateTimeFormat(tag, { hour: 'numeric' });
        const hour12 = dtf.resolvedOptions().hour12;
        if (hour12 !== undefined) {
          return hour12 === false;
        }
        ComposeLogger.w(TAG, `__date_is24HourFormat: Intl hour12 undefined locale=${localeTag}, fallback=skeleton sample`);
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        ComposeLogger.w(TAG, `__date_is24HourFormat Intl failed locale=${localeTag} error=${msg}, fallback=skeleton sample`);
      }
      try {
        if (typeof i18n.getSimpleDateTimeFormatBySkeleton === 'function') {
          const formatter = i18n.getSimpleDateTimeFormatBySkeleton('j', toKitLocale(localeTag));
          const sample = formatter.format(new Date(2024, 0, 1, 14, 0, 0));
          return !sample.includes('PM') && !sample.includes('AM') &&
            !sample.includes('上午') && !sample.includes('下午');
        }
        ComposeLogger.w(TAG, `__date_is24HourFormat: getSimpleDateTimeFormatBySkeleton unavailable locale=${localeTag}, fallback=true`);
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        ComposeLogger.w(TAG, `__date_is24HourFormat skeleton sample failed locale=${localeTag} error=${msg}, fallback=true`);
      }
      ComposeLogger.w(TAG, `__date_is24HourFormat: all methods failed locale=${localeTag}, fallback=true`);
      return true;
    },
  };

  return provider;
}

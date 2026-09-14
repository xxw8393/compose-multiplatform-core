import { i18n } from '@kit.LocalizationKit';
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
  // Date/calendar (aligned with iOS: firstDayOfWeek, weekdayNames, format/parse, short pattern, is24h)
  __date_firstDayOfWeek: (localeTag: string) => number;
  __date_weekdayNames: (localeTag: string) => WeekdayNamesResult;
  __date_format: (utcMillis: number, pattern: string, localeTag: string) => string;
  __date_formatSkeleton: (utcMillis: number, skeleton: string, localeTag: string) => string;
  __date_parse: (dateStr: string, pattern: string, localeTag: string) => number | null;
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
 * Initialize and return the Locale and string provider object.
 * Does not use globalThis (ArkTS compliant). Caller must pass the returned
 * object to controller.registerLocaleAndStringProvider(provider) after init().
 */
export function initLocaleAndStringProviders(
  context?: common.UIAbilityContext,
  messenger?: Messenger | null,
): LocaleAndStringProvider {
  // Get system locale information
  let systemLocale: Intl.Locale | null = null
  try {
    systemLocale = i18n.System.getSystemLocaleInstance()
  } catch (e) {
    ComposeLogger.w(TAG, `Failed to get system locale, using default value: ${JSON.stringify(e)}`)
    try {
      systemLocale = new Intl.Locale('zh-CN')
    } catch (fallbackError) {
      systemLocale = null
    }
  }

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
        const locale = i18n.getSystemLocale()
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
      try {
        if (systemLocale) {
          return systemLocale.toString() || 'zh-CN'
        }
        return i18n.getSystemLocale() || 'zh-CN'
      } catch (e) {
        ComposeLogger.w(TAG, '__locale_getLanguageTag failed, using default value')
        return 'zh-CN'
      }
    },

    __locale_refreshSystemLocale: (): void => {
      try {
        systemLocale = i18n.System.getSystemLocaleInstance()
      } catch (e) {
        ComposeLogger.w(TAG, '__locale_refreshSystemLocale failed, keeping cached locale')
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
        return {
          languageTag: 'zh-CN',
          language: 'zh',
          script: '',
          region: 'CN',
          isRtl: false
        }
      }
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
    },

    __string_toUpperCase: (str: string, localeIdentifier: string): string => {
      if (!str) return str
      try {
        const localeTag = convertLocaleIdentifierToLanguageTag(localeIdentifier || 'zh_CN')
        if (typeof str.toLocaleUpperCase === 'function') {
          return str.toLocaleUpperCase(localeTag)
        }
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
        return density > 0 ? density.toString() : '1';
      } catch (err) {
        const errMsg = err instanceof Error ? err.message : String(err);
        ComposeLogger.e(TAG, `__display_getDensity: Error getting density: ${errMsg}`);
        return '1';
      }
    },

    __theme_getColorMode: (): string => {
      if (!context) {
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
      ComposeLogger.d(TAG, `__date_firstDayOfWeek called, localeTag=${localeTag}`);
      try {
        if (typeof i18n.getCalendar === 'function') {
          const calendar = i18n.getCalendar(localeTag || 'zh-CN', 'gregory');
          if (calendar && typeof calendar.getFirstDayOfWeek === 'function') {
            const raw = calendar.getFirstDayOfWeek();
            const v = (raw - 1);
            const result = (v > 0 ? v : 7);
            ComposeLogger.d(TAG, `__date_firstDayOfWeek i18n.getCalendar path, raw=${raw}, result=${result}`);
            return result;
          }
        }
      } catch (e) {
        ComposeLogger.w(TAG, `__date_firstDayOfWeek failed: ${JSON.stringify(e)}`);
      }
      const region = (localeTag || 'zh-CN').split('-').pop()?.toUpperCase() || 'CN';
      const sundayFirst = ['US', 'IN', 'CN', 'JP', 'KR', 'TW', 'TH', 'SG', 'PH', 'EG', 'SA', 'AE', 'IL'].includes(region);
      const result = sundayFirst ? 7 : 1;
      ComposeLogger.d(TAG, `__date_firstDayOfWeek fallback path, region=${region}, result=${result}`);
      return result;
    },

    __date_weekdayNames: (localeTag: string): WeekdayNamesResult => {
      ComposeLogger.d(TAG, `__date_weekdayNames called, localeTag=${localeTag}`);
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
        ComposeLogger.d(TAG, `__date_weekdayNames Intl path, full=[${full.join(',')}], short=[${short.join(',')}]`);
        return { full, short };
      } catch (e) {
        ComposeLogger.w(TAG, `__date_weekdayNames failed: ${JSON.stringify(e)}`);
        const fallback: WeekdayNamesResult = {
          full: ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'],
          short: ['M', 'T', 'W', 'T', 'F', 'S', 'S']
        };
        ComposeLogger.d(TAG, `__date_weekdayNames using fallback`);
        return fallback;
      }
    },

    __date_format: (utcMillis: number, pattern: string, localeTag: string): string => {
      ComposeLogger.d(TAG, `__date_format called, utcMillis=${utcMillis}, pattern=${pattern}, localeTag=${localeTag}`);
      try {
        if (typeof i18n.getSimpleDateTimeFormatByPattern === 'function') {
          const locale = new Intl.Locale(localeTag || 'zh-CN');
          const formatter = i18n.getSimpleDateTimeFormatByPattern(pattern, locale);
          const date = new Date(utcMillis);
          const result = formatter.format(date);
          ComposeLogger.d(TAG, `__date_format i18n.getSimpleDateTimeFormatByPattern path, result=${result}`);
          return result;
        }
      } catch (e) {
        ComposeLogger.w(TAG, `__date_format getSimpleDateTimeFormatByPattern failed: ${JSON.stringify(e)}`);
      }
      try {
        const date = new Date(utcMillis);
        const opts: Intl.DateTimeFormatOptions = { timeZone: 'UTC' };
        if (pattern.includes('y')) opts.year = pattern.includes('yyyy') ? 'numeric' : '2-digit';
        if (pattern.includes('M')) opts.month = pattern.includes('MM') ? '2-digit' : 'numeric';
        if (pattern.includes('d')) opts.day = pattern.includes('dd') ? '2-digit' : 'numeric';
        const result = new Intl.DateTimeFormat(localeTag || 'zh-CN', opts).format(date);
        ComposeLogger.d(TAG, `__date_format Intl fallback path, result=${result}`);
        return result;
      } catch (e2) {
        ComposeLogger.w(TAG, `__date_format Intl fallback failed: ${JSON.stringify(e2)}`);
        return String(utcMillis);
      }
    },

    __date_formatSkeleton: (utcMillis: number, skeleton: string, localeTag: string): string => {
      ComposeLogger.d(TAG, `__date_formatSkeleton called, utcMillis=${utcMillis}, skeleton=${skeleton}, localeTag=${localeTag}`);
      try {
        if (typeof i18n.getSimpleDateTimeFormatBySkeleton === 'function') {
          const locale = new Intl.Locale(localeTag || 'zh-CN');
          const formatter = i18n.getSimpleDateTimeFormatBySkeleton(skeleton, locale);
          const date = new Date(utcMillis);
          const result = formatter.format(date);
          ComposeLogger.d(TAG, `__date_formatSkeleton i18n.getSimpleDateTimeFormatBySkeleton path, result=${result}`);
          return result;
        }
      } catch (e) {
        ComposeLogger.w(TAG, `__date_formatSkeleton getSimpleDateTimeFormatBySkeleton failed: ${JSON.stringify(e)}`);
      }
      try {
        const date = new Date(utcMillis);
        const result = new Intl.DateTimeFormat(localeTag || 'zh-CN', { dateStyle: 'short', timeZone: 'UTC' }).format(date);
        ComposeLogger.d(TAG, `__date_formatSkeleton Intl fallback path, result=${result}`);
        return result;
      } catch (e2) {
        ComposeLogger.w(TAG, `__date_formatSkeleton Intl fallback failed: ${JSON.stringify(e2)}`);
        return String(utcMillis);
      }
    },

    __date_parse: (dateStr: string, pattern: string, localeTag: string): number | null => {
      ComposeLogger.d(TAG, `__date_parse called, dateStr=${dateStr}, pattern=${pattern}, localeTag=${localeTag}`);
      const t = Date.parse(dateStr);
      if (!Number.isNaN(t)) {
        ComposeLogger.d(TAG, `__date_parse Date.parse path, result=${t}`);
        return t;
      }
      ComposeLogger.d(TAG, `__date_parse no result, returning null`);
      return null;
    },

    __date_getShortDatePattern: (localeTag: string): string => {
      ComposeLogger.d(TAG, `__date_getShortDatePattern called, localeTag=${localeTag}`);
      try {
        if (typeof i18n.getSimpleDateTimeFormatBySkeleton === 'function') {
          const locale = new Intl.Locale(localeTag || 'zh-CN');
          const formatter = i18n.getSimpleDateTimeFormatBySkeleton('yMd', locale);
          const sample = formatter.format(new Date(2024, 0, 2));
          if (sample.includes('/')) {
            ComposeLogger.d(TAG, `__date_getShortDatePattern i18n path sample=${sample}, result=yyyy/MM/dd`);
            return 'yyyy/MM/dd';
          }
          if (sample.includes('-')) {
            ComposeLogger.d(TAG, `__date_getShortDatePattern i18n path sample=${sample}, result=yyyy-MM-dd`);
            return 'yyyy-MM-dd';
          }
          if (sample.includes('.')) {
            ComposeLogger.d(TAG, `__date_getShortDatePattern i18n path sample=${sample}, result=yyyy.MM.dd`);
            return 'yyyy.MM.dd';
          }
        }
      } catch (e) {
        ComposeLogger.w(TAG, `__date_getShortDatePattern failed: ${JSON.stringify(e)}`);
      }
      const region = (localeTag || 'zh-CN').split('-').pop()?.toUpperCase() || 'CN';
      let result: string;
      if (['US', 'PH', 'FM', 'GU', 'VI'].includes(region)) result = 'MM/dd/yyyy';
      else if (['CN', 'JP', 'KR', 'TW'].includes(region)) result = 'yyyy/MM/dd';
      else if (['DE', 'FR', 'IN', 'GB', 'BR'].includes(region)) result = 'dd/MM/yyyy';
      else result = 'yyyy-MM-dd';
      ComposeLogger.d(TAG, `__date_getShortDatePattern fallback region=${region}, result=${result}`);
      return result;
    },

    __date_is24HourFormat: (localeTag: string): boolean => {
      ComposeLogger.d(TAG, `__date_is24HourFormat called, localeTag=${localeTag}`);
      try {
        const dtf = new Intl.DateTimeFormat(localeTag || 'zh-CN', { hour: 'numeric' });
        const sample = dtf.format(new Date(2024, 0, 1, 14, 0, 0));
        const is24h = !sample.includes('PM') && !sample.includes('AM');
        ComposeLogger.d(TAG, `__date_is24HourFormat sample=${sample}, result=${is24h}`);
        return is24h;
      } catch (e) {
        ComposeLogger.w(TAG, `__date_is24HourFormat failed: ${JSON.stringify(e)}`);
        ComposeLogger.d(TAG, `__date_is24HourFormat fallback result=true`);
        return true;
      }
    },
  };

  return provider;
}

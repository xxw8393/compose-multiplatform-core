/*
 * Minimal ICU C API declarations for Kotlin/Native cinterop and ohos_icu_shim.
 *
 * Signatures and enum values match HarmonyOS libicu (ICU4C). Only symbols used by
 * OhosIcuTextPlatformHelper.kt are declared here.
 */
#ifndef OHOS_ICU_BINDINGS_H
#define OHOS_ICU_BINDINGS_H

#include <stdint.h>

typedef int8_t UBool;
typedef uint16_t UChar;
typedef int32_t UErrorCode;
typedef double UDate;

#define U_ZERO_ERROR 0

typedef struct UBreakIterator UBreakIterator;
typedef struct UCalendar UCalendar;

typedef struct UFieldPosition {
    int32_t field;
    int32_t beginIndex;
    int32_t endIndex;
} UFieldPosition;

typedef enum UCalendarType {
    UCAL_TRADITIONAL = 0,
    UCAL_DEFAULT = UCAL_TRADITIONAL,
    UCAL_GREGORIAN = 1,
} UCalendarType;

typedef enum UCalendarAttribute {
    UCAL_LENIENT = 0,
    UCAL_FIRST_DAY_OF_WEEK = 1,
    UCAL_MINIMAL_DAYS_IN_FIRST_WEEK = 2,
    UCAL_REPEATED_WALL_TIME = 3,
    UCAL_SKIPPED_WALL_TIME = 4,
} UCalendarAttribute;

typedef enum UDateFormatStyle {
    UDAT_FULL = 0,
    UDAT_LONG = 1,
    UDAT_MEDIUM = 2,
    UDAT_SHORT = 3,
    UDAT_DEFAULT = UDAT_MEDIUM,
    UDAT_RELATIVE = (1 << 7),
    UDAT_FULL_RELATIVE = UDAT_FULL | UDAT_RELATIVE,
    UDAT_LONG_RELATIVE = UDAT_LONG | UDAT_RELATIVE,
    UDAT_MEDIUM_RELATIVE = UDAT_MEDIUM | UDAT_RELATIVE,
    UDAT_SHORT_RELATIVE = UDAT_SHORT | UDAT_RELATIVE,
    UDAT_NONE = -1,
    UDAT_PATTERN = -2,
} UDateFormatStyle;

typedef enum UDateFormatSymbolType {
    UDAT_ERAS = 0,
    UDAT_MONTHS = 1,
    UDAT_SHORT_MONTHS = 2,
    UDAT_WEEKDAYS = 3,
    UDAT_SHORT_WEEKDAYS = 4,
    UDAT_AM_PMS = 5,
    UDAT_LOCALIZED_CHARS = 6,
    UDAT_ERA_NAMES = 7,
    UDAT_NARROW_MONTHS = 8,
    UDAT_NARROW_WEEKDAYS = 9,
} UDateFormatSymbolType;

/* uloc */
int32_t uloc_forLanguageTag(
    const char* langtag,
    char* localeID,
    int32_t localeIDCapacity,
    int32_t* parsedLength,
    UErrorCode* err);

int32_t uloc_getLanguage(
    const char* localeID,
    char* language,
    int32_t languageCapacity,
    UErrorCode* err);

int32_t uloc_getScript(
    const char* localeID,
    char* script,
    int32_t scriptCapacity,
    UErrorCode* err);

int32_t uloc_getCountry(
    const char* localeID,
    char* country,
    int32_t countryCapacity,
    UErrorCode* err);

UBool uloc_isRightToLeft(const char* locale);

/* ustring */
UChar* u_strFromUTF8(
    UChar* dest,
    int32_t destCapacity,
    int32_t* pDestLength,
    const char* src,
    int32_t srcLength,
    UErrorCode* pErrorCode);

char* u_strToUTF8(
    char* dest,
    int32_t destCapacity,
    int32_t* pDestLength,
    const UChar* src,
    int32_t srcLength,
    UErrorCode* pErrorCode);

int32_t u_strToUpper(
    UChar* dest,
    int32_t destCapacity,
    const UChar* src,
    int32_t srcLength,
    const char* locale,
    UErrorCode* pErrorCode);

int32_t u_strToLower(
    UChar* dest,
    int32_t destCapacity,
    const UChar* src,
    int32_t srcLength,
    const char* locale,
    UErrorCode* pErrorCode);

int32_t u_strToTitle(
    UChar* dest,
    int32_t destCapacity,
    const UChar* src,
    int32_t srcLength,
    UBreakIterator* titleIter,
    const char* locale,
    UErrorCode* pErrorCode);

/* ucal */
UCalendar* ucal_open(
    const UChar* zoneID,
    int32_t len,
    const char* locale,
    UCalendarType type,
    UErrorCode* status);

void ucal_close(UCalendar* cal);

int32_t ucal_getAttribute(const UCalendar* cal, UCalendarAttribute attr);

#endif /* OHOS_ICU_BINDINGS_H */

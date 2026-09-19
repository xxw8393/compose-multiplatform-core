/*
 * ICU udat declarations for ohos_icu_shim.cpp only (not exposed to Kotlin cinterop).
 * HarmonyOS libicu uses `typedef void* UDateFormat`.
 */
#ifndef OHOS_ICU_NATIVE_H
#define OHOS_ICU_NATIVE_H

#include "ohos_icu_bindings.h"

typedef void* UDateFormatNative;

#ifdef __cplusplus
extern "C" {
#endif

UDateFormatNative udat_open(
    UDateFormatStyle timeStyle,
    UDateFormatStyle dateStyle,
    const char* locale,
    const UChar* tzID,
    int32_t tzIDLength,
    const UChar* pattern,
    int32_t patternLength,
    UErrorCode* status);

void udat_close(UDateFormatNative format);

UDate udat_parse(
    const UDateFormatNative format,
    const UChar* text,
    int32_t textLength,
    int32_t* parsePos,
    UErrorCode* status);

int32_t udat_countSymbols(const UDateFormatNative fmt, UDateFormatSymbolType type);

int32_t udat_getSymbols(
    const UDateFormatNative fmt,
    UDateFormatSymbolType type,
    int32_t symbolIndex,
    UChar* result,
    int32_t resultLength,
    UErrorCode* status);

int32_t udat_format(
    const UDateFormatNative format,
    UDate dateToFormat,
    UChar* result,
    int32_t resultLength,
    UFieldPosition* position,
    UErrorCode* status);

int32_t udat_toPattern(
    const UDateFormatNative fmt,
    UBool localized,
    UChar* result,
    int32_t resultLength,
    UErrorCode* status);

#ifdef __cplusplus
}
#endif

#endif /* OHOS_ICU_NATIVE_H */

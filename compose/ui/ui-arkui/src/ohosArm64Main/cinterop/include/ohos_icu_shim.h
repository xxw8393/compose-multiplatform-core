/*
 * ICU UDateFormat wrappers for Kotlin/Native cinterop.
 * All UDateFormat handles are exposed as opaque void* to avoid cinterop type issues.
 */
#ifndef OHOS_ICU_SHIM_H
#define OHOS_ICU_SHIM_H

#include "ohos_icu_bindings.h"

#ifdef __cplusplus
extern "C" {
#endif

void* ohos_udat_open(
    UDateFormatStyle timeStyle,
    UDateFormatStyle dateStyle,
    const char* locale,
    const UChar* tzID,
    int32_t tzIDLength,
    const UChar* pattern,
    int32_t patternLength,
    UErrorCode* status
);

void ohos_udat_close(void* fmt);

UDate ohos_udat_parse(
    void* fmt,
    const UChar* text,
    int32_t textLength,
    int32_t* parsePos,
    UErrorCode* status
);

int32_t ohos_udat_countSymbols(void* fmt, UDateFormatSymbolType type);

int32_t ohos_udat_getSymbols(
    void* fmt,
    UDateFormatSymbolType type,
    int32_t symbolIndex,
    UChar* result,
    int32_t resultLength,
    UErrorCode* status
);

int32_t ohos_udat_format(
    void* fmt,
    UDate dateToFormat,
    UChar* result,
    int32_t resultLength,
    UFieldPosition* position,
    UErrorCode* status
);

int32_t ohos_udat_toPattern(
    void* fmt,
    UBool localized,
    UChar* result,
    int32_t resultLength,
    UErrorCode* status
);

#ifdef __cplusplus
}
#endif

#endif /* OHOS_ICU_SHIM_H */

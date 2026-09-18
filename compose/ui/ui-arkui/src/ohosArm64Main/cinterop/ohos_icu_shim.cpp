#include "ohos_icu_bindings.h"
#include "ohos_icu_native.h"
#include "ohos_icu_shim.h"

void* ohos_udat_open(
    UDateFormatStyle timeStyle,
    UDateFormatStyle dateStyle,
    const char* locale,
    const UChar* tzID,
    int32_t tzIDLength,
    const UChar* pattern,
    int32_t patternLength,
    UErrorCode* status
) {
    return udat_open(timeStyle, dateStyle, locale, tzID, tzIDLength, pattern, patternLength, status);
}

void ohos_udat_close(void* fmt) {
    if (fmt != nullptr) {
        udat_close((UDateFormatNative)fmt);
    }
}

UDate ohos_udat_parse(
    void* fmt,
    const UChar* text,
    int32_t textLength,
    int32_t* parsePos,
    UErrorCode* status
) {
    return udat_parse((UDateFormatNative)fmt, text, textLength, parsePos, status);
}

int32_t ohos_udat_countSymbols(void* fmt, UDateFormatSymbolType type) {
    return udat_countSymbols((UDateFormatNative)fmt, type);
}

int32_t ohos_udat_getSymbols(
    void* fmt,
    UDateFormatSymbolType type,
    int32_t symbolIndex,
    UChar* result,
    int32_t resultLength,
    UErrorCode* status
) {
    return udat_getSymbols((UDateFormatNative)fmt, type, symbolIndex, result, resultLength, status);
}

int32_t ohos_udat_format(
    void* fmt,
    UDate dateToFormat,
    UChar* result,
    int32_t resultLength,
    UFieldPosition* position,
    UErrorCode* status
) {
    return udat_format((UDateFormatNative)fmt, dateToFormat, result, resultLength, position, status);
}

int32_t ohos_udat_toPattern(
    void* fmt,
    UBool localized,
    UChar* result,
    int32_t resultLength,
    UErrorCode* status
) {
    return udat_toPattern((UDateFormatNative)fmt, localized, result, resultLength, status);
}

package androidx.compose.ui.text.platform

import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.nApiValue
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.text.intl.OhosPlatformLocale
import androidx.compose.ui.platform.makeSynchronizedObject
import androidx.compose.ui.platform.synchronized
import androidx.compose.ui.platform.SynchronizedObject

internal class OhosNapiTextPlatformProvider : OhosTextPlatformProvider {

    companion object {
        private val lock = makeSynchronizedObject()
        private var cachedLanguage: String? = null
        private var cachedScript: String? = null
        private var cachedRegion: String? = null
        private var cachedLanguageTag: String? = null
        private var cachedIsRtl: Boolean? = null
        private var cachedPreferredLanguages: List<OhosPlatformLocale>? = null
        private var cachedDisplayDensity: Float? = null
        private var cachedIsSystemDarkTheme: Boolean? = null
        private val cachedParsedLocales = mutableMapOf<String, OhosPlatformLocale>()

        fun clear() {
            synchronized(lock) {
                cachedLanguage = null
                cachedScript = null
                cachedRegion = null
                cachedLanguageTag = null
                cachedIsRtl = null
                cachedPreferredLanguages = null
                cachedDisplayDensity = null
                cachedIsSystemDarkTheme = null
                cachedParsedLocales.clear()
            }
        }
    }

    override fun invalidatePlatformCaches() {
        invokeLocaleRefreshOnProvider()
        clear()
        kLog.d("OhosNapiTextPlatformProvider: platform caches cleared")
    }

    /** @see invalidatePlatformCaches */
    internal fun clearLocaleCache() = invalidatePlatformCaches()

    override fun getDisplayDensity(): Float {
        synchronized(lock) {
            cachedDisplayDensity?.let { return it }
        }
        val density = loadDisplayDensityFromNapi()
        synchronized(lock) {
            cachedDisplayDensity = density
        }
        return density
    }

    override fun isSystemDarkTheme(): Boolean {
        synchronized(lock) {
            cachedIsSystemDarkTheme?.let { return it }
        }
        val dark = loadIsSystemDarkThemeFromNapi()
        synchronized(lock) {
            cachedIsSystemDarkTheme = dark
        }
        return dark
    }

    private fun loadDisplayDensityFromNapi(): Float {
        val raw = callGlobalFunction("__display_getDensity") ?: return 1f
        return raw.toFloatOrNull()?.takeIf { it > 0f } ?: 1f
    }

    /**
     * ArkTS [__theme_getColorMode]: "0" = dark, "1" = light, "-1" = not set (treat as light).
     */
    private fun loadIsSystemDarkThemeFromNapi(): Boolean {
        val raw = callGlobalFunction("__theme_getColorMode") ?: return false
        return raw.trim() == "0"
    }

    private fun invokeLocaleRefreshOnProvider() {
        try {
            val target = getProviderOrGlobal() ?: return
            val func = JsEnv.getNamedProperty(target, "__locale_refreshSystemLocale") ?: return
            JsEnv.callFunction(target, func)
        } catch (e: Exception) {
            kLog.d("OhosNapiTextPlatformProvider.invokeLocaleRefreshOnProvider: ${e.message}")
        }
    }

    private fun parseLanguageTagFallback(languageTag: String): OhosPlatformLocale {
        val parts = languageTag.split('-', '_')
        val language = parts.getOrNull(0) ?: "zh"
        var script = ""
        var region = ""
        if (parts.size > 1) {
            val p1 = parts[1]
            if (p1.length == 4) {
                script = p1
                if (parts.size > 2) {
                    region = parts[2]
                }
            } else {
                region = p1
            }
        }
        val isRtl = language == "ar" || language == "he" || language == "fa" || language == "ur"
        return OhosPlatformLocale(languageTag, language, script, region, isRtl)
    }

    /** Use registered locale/string provider (ArkTS no globalThis); fallback to global for compatibility. */
    private fun getProviderOrGlobal() =
        JsEnv.getLocaleProvider() ?: JsEnv.getGlobal()

    override fun getLanguage(): String {
        synchronized(lock) {
            cachedLanguage?.let { return it }
        }
        if (!JsEnv.isOnNapiOwnerThread()) return "zh"
        val result = callGlobalFunction("__locale_getLanguage") ?: "zh"
        synchronized(lock) {
            cachedLanguage = result
        }
        return result
    }

    override fun getScript(): String {
        synchronized(lock) {
            cachedScript?.let { return it }
        }
        if (!JsEnv.isOnNapiOwnerThread()) return ""
        val result = callGlobalFunction("__locale_getScript") ?: ""
        synchronized(lock) {
            cachedScript = result
        }
        return result
    }

    override fun getRegion(): String {
        synchronized(lock) {
            cachedRegion?.let { return it }
        }
        if (!JsEnv.isOnNapiOwnerThread()) return "CN"
        val result = callGlobalFunction("__locale_getRegion") ?: "CN"
        synchronized(lock) {
            cachedRegion = result
        }
        return result
    }

    override fun getLanguageTag(): String {
        synchronized(lock) {
            cachedLanguageTag?.let { return it }
        }
        if (!JsEnv.isOnNapiOwnerThread()) return "zh-CN"
        val result = callGlobalFunction("__locale_getLanguageTag") ?: "zh-CN"
        synchronized(lock) {
            cachedLanguageTag = result
        }
        return result
    }

    override fun isRtl(): Boolean {
        synchronized(lock) {
            cachedIsRtl?.let { return it }
        }
        if (!JsEnv.isOnNapiOwnerThread()) return false
        return try {
            val target = getProviderOrGlobal()
            if (target == null) {
                return false
            }

            val func = JsEnv.getNamedProperty(target, "__locale_isRtl")
            if (func == null) {
                kLog.d("OhosNapiTextPlatformProvider.isRtl: not found, 返回false")
                return false
            }

            val result = JsEnv.callFunction(target, func)
            val isRtl = result?.let { JsEnv.getValueBool(it) } ?: false
            synchronized(lock) {
                cachedIsRtl = isRtl
            }
            return isRtl
        } catch (e: Exception) {
            kLog.d("OhosNapiTextPlatformProvider.isRtl: error, ${e.message},return false")
            false
        }
    }


    override fun getPreferredLanguages(): List<OhosPlatformLocale> {
        synchronized(lock) {
            cachedPreferredLanguages?.let { return it }
        }
        if (!JsEnv.isOnNapiOwnerThread()) {
            val tag = getLanguageTag()
            val parsed = parseLanguageTag(tag)
            val locales = listOf(parsed)
            synchronized(lock) {
                cachedPreferredLanguages = locales
            }
            return locales
        }
        val locales = try {
            val target = getProviderOrGlobal()
            if (target == null) {
                kLog.d("OhosNapiTextPlatformProvider.getPreferredLanguages: provider is null, fallback")
                listOf(OhosPlatformLocale("zh-CN", "zh", "", "CN", false))
            } else {
                val func = JsEnv.getNamedProperty(target, "__locale_getPreferredLanguages")
                if (func == null) {
                    val languageTag = callGlobalFunction("__locale_getLanguageTag") ?: "zh-CN"
                    val parsed = parseLanguageTag(languageTag)
                    listOf(parsed)
                } else {
                    val result = JsEnv.callFunction(target, func)
                    if (result == null) {
                        listOf(OhosPlatformLocale("zh-CN", "zh", "", "CN", false))
                    } else {
                        val arrayLength = JsEnv.getArrayLength(result)
                        if (arrayLength > 0) {
                            val list = mutableListOf<OhosPlatformLocale>()
                            for (i in 0 until arrayLength) {
                                val item = JsEnv.getElement(result, i)
                                if (item != null) {
                                    val languageTag = JsEnv.getNamedProperty(item, "languageTag")
                                        ?.let { JsEnv.getValueStringUtf8(it) } ?: "zh-CN"

                                    val language = JsEnv.getNamedProperty(item, "language")
                                        ?.let { JsEnv.getValueStringUtf8(it) } ?: "zh"

                                    val script = JsEnv.getNamedProperty(item, "script")
                                        ?.let { JsEnv.getValueStringUtf8(it) } ?: ""

                                    val region = JsEnv.getNamedProperty(item, "region")
                                        ?.let { JsEnv.getValueStringUtf8(it) } ?: "CN"

                                    val isRtl = JsEnv.getNamedProperty(item, "isRtl")
                                        ?.let { JsEnv.getValueBool(it) } ?: false

                                    list.add(OhosPlatformLocale(languageTag, language, script, region, isRtl))
                                }
                            }
                            list
                        } else {
                            val languageTag = callGlobalFunction("__locale_getLanguageTag") ?: "zh-CN"
                            val parsed = parseLanguageTag(languageTag)
                            listOf(parsed)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            kLog.d("OhosNapiTextPlatformProvider.getPreferredLanguages: error, ${e.message}")
            val languageTag = callGlobalFunction("__locale_getLanguageTag") ?: "zh-CN"
            val parsed = parseLanguageTag(languageTag)
            listOf(parsed)
        }
        synchronized(lock) {
            cachedPreferredLanguages = locales
        }
        return locales
    }

    override fun parseLanguageTag(languageTag: String): OhosPlatformLocale {
        synchronized(lock) {
            cachedParsedLocales[languageTag]?.let { return it }
        }
        if (!JsEnv.isOnNapiOwnerThread()) {
            val parsed = parseLanguageTagFallback(languageTag)
            synchronized(lock) {
                if (cachedParsedLocales.size >= 100) {
                    val firstKey = cachedParsedLocales.keys.firstOrNull()
                    if (firstKey != null) {
                        cachedParsedLocales.remove(firstKey)
                    }
                }
                cachedParsedLocales[languageTag] = parsed
            }
            return parsed
        }
        val parsed = try {
            val target = getProviderOrGlobal()
            if (target == null) {
                OhosPlatformLocale(languageTag, "zh", "", "CN", false)
            } else {
                val func = JsEnv.getNamedProperty(target, "__locale_parseLanguageTag")
                if (func == null) {
                    OhosPlatformLocale(languageTag, "zh", "", "CN", false)
                } else {
                    val languageTagValue = languageTag.nApiValue()
                    if (languageTagValue == null) {
                        OhosPlatformLocale(languageTag, "zh", "", "CN", false)
                    } else {
                        val result = JsEnv.callFunction(target, func, languageTagValue)
                        if (result == null) {
                            OhosPlatformLocale(languageTag, "zh", "", "CN", false)
                        } else {
                            // 从NAPI结果对象中提取属性
                            val resultLanguageTag = JsEnv.getNamedProperty(result, "languageTag")
                                ?.let { JsEnv.getValueStringUtf8(it) } ?: languageTag

                            val resultLanguage = JsEnv.getNamedProperty(result, "language")
                                ?.let { JsEnv.getValueStringUtf8(it) } ?: "zh"

                            val resultScript = JsEnv.getNamedProperty(result, "script")
                                ?.let { JsEnv.getValueStringUtf8(it) } ?: ""

                            val resultRegion = JsEnv.getNamedProperty(result, "region")
                                ?.let { JsEnv.getValueStringUtf8(it) } ?: "CN"

                            val resultIsRtl = JsEnv.getNamedProperty(result, "isRtl")
                                ?.let { JsEnv.getValueBool(it) } ?: false

                            OhosPlatformLocale(
                                languageTag = resultLanguageTag,
                                language = resultLanguage,
                                script = resultScript,
                                region = resultRegion,
                                isRtl = resultIsRtl
                            )
                        }
                    }
                }
            }
        } catch (e: Exception) {
            kLog.d("OhosNapiTextPlatformProvider.parseLanguageTag: error, ${e.message}, fallback")
            OhosPlatformLocale(languageTag, "zh", "", "CN", false)
        }
        synchronized(lock) {
            if (cachedParsedLocales.size >= 100) {
                val firstKey = cachedParsedLocales.keys.firstOrNull()
                if (firstKey != null) {
                    cachedParsedLocales.remove(firstKey)
                }
            }
            cachedParsedLocales[languageTag] = parsed
        }
        return parsed
    }

    // ========== 字符串处理相关方法实现 ==========

    override fun toUpperCase(string: String, languageTag: String): String {
        if (!JsEnv.isOnNapiOwnerThread()) {
            return string.uppercase()
        }
        val result = callStringFunction("__string_toUpperCase", string, languageTag) ?: run {
            val fallback = string.uppercase()
            fallback
        }
        return result
    }

    override fun toLowerCase(string: String, languageTag: String): String {
        if (!JsEnv.isOnNapiOwnerThread()) {
            return string.lowercase()
        }
        val result = callStringFunction("__string_toLowerCase", string, languageTag) ?: run {
            val fallback = string.lowercase()
            fallback
        }
        return result
    }

    override fun capitalize(string: String, languageTag: String): String {
        if (string.isEmpty()) return string
        if (!JsEnv.isOnNapiOwnerThread()) {
            return string.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase() else ch.toString()
            }
        }
        val result = callStringFunction("__string_capitalize", string, languageTag) ?: run {
            val fallback = string.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase() else ch.toString()
            }
            fallback
        }
        return result
    }

    override fun decapitalize(string: String, languageTag: String): String {
        if (string.isEmpty()) return string
        if (!JsEnv.isOnNapiOwnerThread()) {
            return string.replaceFirstChar { ch ->
                if (ch.isUpperCase()) ch.lowercase() else ch.toString()
            }
        }
        val result = callStringFunction("__string_decapitalize", string, languageTag) ?: run {
            val fallback = string.replaceFirstChar { ch ->
                if (ch.isUpperCase()) ch.lowercase() else ch.toString()
            }
            fallback
        }
        return result
    }

    // ========== Date/calendar (aligned with iOS, via LocaleProvider __date_*) ==========

    override fun getDateFirstDayOfWeek(localeTag: String): Int {
        if (!JsEnv.isOnNapiOwnerThread()) return 1
        return callDateFunction1String("__date_firstDayOfWeek", localeTag, 1) { JsEnv.getValueInt32(it, 1) }
    }

    override fun getDateWeekdayNames(localeTag: String): List<Pair<String, String>> {
        if (!JsEnv.isOnNapiOwnerThread()) return defaultWeekdayNames()
        return try {
            val target = getProviderOrGlobal() ?: return defaultWeekdayNames()
            val func = JsEnv.getNamedProperty(target, "__date_weekdayNames") ?: return defaultWeekdayNames()
            val localeValue = localeTag.nApiValue() ?: return defaultWeekdayNames()
            val result = JsEnv.callFunction(target, func, localeValue) ?: return defaultWeekdayNames()
            val fullArr = JsEnv.getNamedProperty(result, "full") ?: return defaultWeekdayNames()
            val shortArr = JsEnv.getNamedProperty(result, "short") ?: return defaultWeekdayNames()
            val n = JsEnv.getArrayLength(fullArr)
            if (n != 7 || JsEnv.getArrayLength(shortArr) != 7) return defaultWeekdayNames()
            (0 until 7).map { i ->
                val f = JsEnv.getElement(fullArr, i)?.let { JsEnv.getValueStringUtf8(it) } ?: ""
                val s = JsEnv.getElement(shortArr, i)?.let { JsEnv.getValueStringUtf8(it) } ?: ""
                f to s
            }
        } catch (e: Exception) {
            kLog.d("OhosNapiTextPlatformProvider.getDateWeekdayNames: ${e.message}")
            defaultWeekdayNames()
        }
    }

    override fun formatDateWithPattern(utcTimeMillis: Long, pattern: String, localeTag: String): String? {
        if (!JsEnv.isOnNapiOwnerThread()) return null
        return callDateFunction3("__date_format", utcTimeMillis, pattern, localeTag)
    }

    override fun formatDateWithSkeleton(utcTimeMillis: Long, skeleton: String, localeTag: String): String? {
        if (!JsEnv.isOnNapiOwnerThread()) return null
        return callDateFunction3("__date_formatSkeleton", utcTimeMillis, skeleton, localeTag)
    }

    override fun parseDate(dateStr: String, pattern: String, localeTag: String): Long? {
        if (!JsEnv.isOnNapiOwnerThread()) return null
        return try {
            val target = getProviderOrGlobal() ?: return null
            val func = JsEnv.getNamedProperty(target, "__date_parse") ?: return null
            val a = dateStr.nApiValue() ?: return null
            val b = pattern.nApiValue() ?: return null
            val c = localeTag.nApiValue() ?: return null
            val result = JsEnv.callFunction(target, func, a, b, c) ?: return null
            val l = JsEnv.getValueInt64(result)
            if (l != null) l else JsEnv.getValueDouble(result)?.toLong()
        } catch (e: Exception) {
            kLog.d("OhosNapiTextPlatformProvider.parseDate: ${e.message}")
            null
        }
    }

    override fun getDateShortDatePattern(localeTag: String): String? {
        if (!JsEnv.isOnNapiOwnerThread()) return null
        return callDateFunction1String("__date_getShortDatePattern", localeTag, null as String?) { JsEnv.getValueStringUtf8(it) }
    }

    override fun isDate24HourFormat(localeTag: String): Boolean {
        if (!JsEnv.isOnNapiOwnerThread()) return true
        return callDateFunction1String("__date_is24HourFormat", localeTag, true) { JsEnv.getValueBool(it) ?: true }
    }

    private fun defaultWeekdayNames(): List<Pair<String, String>> = listOf(
        "Monday" to "M", "Tuesday" to "T", "Wednesday" to "W", "Thursday" to "T",
        "Friday" to "F", "Saturday" to "S", "Sunday" to "S"
    )

    private fun <R> callDateFunction1String(
        functionName: String,
        localeTag: String,
        default: R,
        extract: (platform.ArkTS.ArkTS_Napi_NativeModule.napi_value?) -> R
    ): R {
        return try {
            val target = getProviderOrGlobal() ?: return default
            val func = JsEnv.getNamedProperty(target, functionName) ?: return default
            val arg = localeTag.nApiValue() ?: return default
            val result = JsEnv.callFunction(target, func, arg)
            result?.let { extract(it) } ?: default
        } catch (e: Exception) {
            kLog.d("OhosNapiTextPlatformProvider.callDateFunction1String($functionName): ${e.message}")
            default
        }
    }

    private fun callDateFunction3(
        functionName: String,
        utcTimeMillis: Long,
        patternOrSkeleton: String,
        localeTag: String
    ): String? {
        return try {
            val target = getProviderOrGlobal() ?: return null
            val func = JsEnv.getNamedProperty(target, functionName) ?: return null
            val arg0 = utcTimeMillis.nApiValue()
            val arg1 = patternOrSkeleton.nApiValue()
            val arg2 = localeTag.nApiValue()
            if (arg0 == null || arg1 == null || arg2 == null) return null
            val result = JsEnv.callFunction(target, func, arg0, arg1, arg2)
            result?.let { JsEnv.getValueStringUtf8(it) }
        } catch (e: Exception) {
            kLog.d("OhosNapiTextPlatformProvider.callDateFunction3($functionName): ${e.message}")
            null
        }
    }

    private fun callGlobalFunction(functionName: String): String? {
        return try {
            val target = getProviderOrGlobal()
            if (target == null) {
                return null
            }

            val func = JsEnv.getNamedProperty(target, functionName)
            if (func == null) {
                return null
            }

            val result = JsEnv.callFunction(target, func)
            val value = result?.let { JsEnv.getValueStringUtf8(it) }
            value
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 调用 ArkTS provider 上的字符串处理函数（带 locale 参数）
     */
    private fun callStringFunction(functionName: String, input: String, localeIdentifier: String): String? {
        return try {
            val target = getProviderOrGlobal()
            if (target == null) {
                return null
            }

            val func = JsEnv.getNamedProperty(target, functionName)
            if (func == null) {
                return null
            }

            val inputValue = input.nApiValue()
            if (inputValue == null) {
                return null
            }

            val localeValue = localeIdentifier.nApiValue()
            if (localeValue == null) {
                return null
            }

            val result = JsEnv.callFunction(target, func, inputValue, localeValue)
            val value = result?.let { JsEnv.getValueStringUtf8(it) }
            value
        } catch (e: Exception) {
            kLog.d("OhosNapiTextPlatformProvider.callStringFunction: error, functionName=$functionName, error=${e.message}")
            null
        }
    }
}

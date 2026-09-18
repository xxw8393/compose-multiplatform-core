package androidx.compose.ui.text.platform

import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.nApiValue
import androidx.compose.ui.platform.makeSynchronizedObject
import androidx.compose.ui.platform.synchronized
import androidx.compose.ui.text.intl.OhosPlatformLocale
import androidx.compose.ui.text.platform.icu.OhosIcuTextPlatformHelper
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value

/**
 * Single OHOS [OhosTextPlatformProvider].
 *
 * - Environment (locale / density / theme / app tag / preferred): NAPI snapshot for other threads.
 * - Case / parse / calendar / date: ICU first, then Kotlin tables, then NAPI.
 *
 * NAPI is only entered through [napiOrNull]. External lifecycle is [invalidatePlatformCaches] only.
 */
internal class OhosNapiTextPlatformProvider : OhosTextPlatformProvider {

    init {
        Environment.invalidate()
    }

    override fun invalidatePlatformCaches() {
        Results.clear()
        Environment.invalidate()
        Environment.tryRefresh()
    }

    override fun getLanguage(): String = Environment.read().language

    override fun getScript(): String = Environment.read().script

    override fun getRegion(): String = Environment.read().region

    override fun getLanguageTag(): String = Environment.read().languageTag

    override fun isRtl(): Boolean = Environment.read().isRtl

    override fun getDisplayDensity(): Float = Environment.read().displayDensity

    override fun isSystemDarkTheme(): Boolean = Environment.read().isSystemDarkTheme

    override fun getApplicationLanguageTag(): String = Environment.read().applicationLanguageTag

    override fun setApplicationLanguageTag(languageTag: String) {
        val ok = napiOrNull {
            val target = localeTarget() ?: return@napiOrNull false
            val func = JsEnv.getNamedProperty(target, "__locale_setApplicationLanguageTag")
                ?: return@napiOrNull false
            val tagValue = languageTag.nApiValue() ?: return@napiOrNull false
            JsEnv.callFunction(target, func, tagValue)
            true
        } == true
        if (ok) invalidatePlatformCaches()
    }

    override fun getPreferredLanguages(): List<OhosPlatformLocale> {
        Environment.read().preferredLanguages?.let { return it }
        return listOf(parseLanguageTag(Environment.read().languageTag))
    }

    override fun parseLanguageTag(languageTag: String): OhosPlatformLocale =
        Results.getOrCompute("parse:$languageTag") {
            runCatching {
                OhosIcuTextPlatformHelper.parseLanguageTag(languageTag)
            }.getOrElse { error ->
                kLog.w(
                    "OhosLocaleRoute: api=parseLanguageTag fallback icu->napi " +
                        "reason=${error.message ?: "exception"}",
                )
                parseLanguageTagFromNapi(languageTag)
            }
        } ?: parseLanguageTagFallback(languageTag)

    override fun toUpperCase(string: String, languageTag: String): String =
        icuThenKotlinString(
            api = "toUpperCase",
            capi = { OhosIcuTextPlatformHelper.toUpperCase(string, languageTag) },
            kotlin = { string.uppercase() },
        )

    override fun toLowerCase(string: String, languageTag: String): String =
        icuThenKotlinString(
            api = "toLowerCase",
            capi = { OhosIcuTextPlatformHelper.toLowerCase(string, languageTag) },
            kotlin = { string.lowercase() },
        )

    override fun capitalize(string: String, languageTag: String): String {
        if (string.isEmpty()) return string
        return icuThenKotlinString(
            api = "capitalize",
            capi = { OhosIcuTextPlatformHelper.capitalize(string, languageTag) },
            kotlin = { capitalizeForDegradation(string) },
        )
    }

    override fun decapitalize(string: String, languageTag: String): String {
        if (string.isEmpty()) return string
        return icuThenKotlinString(
            api = "decapitalize",
            capi = { OhosIcuTextPlatformHelper.decapitalize(string, languageTag) },
            kotlin = {
                string.replaceFirstChar { ch ->
                    if (ch.isUpperCase()) ch.lowercase() else ch.toString()
                }
            },
        )
    }

    override fun getDateFirstDayOfWeek(localeTag: String): Int =
        Results.getOrCompute("firstDay:$localeTag") {
            icuThenNapiOrNull(
                api = "getDateFirstDayOfWeek",
                capi = { OhosIcuTextPlatformHelper.getDateFirstDayOfWeek(localeTag) },
                napi = { callDateInt("__date_firstDayOfWeek", localeTag) },
            )
        } ?: 1

    override fun getDateWeekdayNames(localeTag: String): List<Pair<String, String>> =
        Results.getOrCompute("weekday:$localeTag") {
            icuThenNapiOrNull(
                api = "getDateWeekdayNames",
                capi = { OhosIcuTextPlatformHelper.getDateWeekdayNames(localeTag) },
                napi = { loadWeekdayNamesFromNapi(localeTag) },
            )
        } ?: defaultWeekdayNames()

    override fun isDate24HourFormat(localeTag: String): Boolean =
        Results.getOrCompute("24h:$localeTag") {
            icuThenNapiOrNull(
                api = "isDate24HourFormat",
                capi = { OhosIcuTextPlatformHelper.isDate24HourFormat(localeTag) },
                napi = { callDateBool("__date_is24HourFormat", localeTag) },
            )
        } ?: true

    override fun formatDateWithPattern(
        utcTimeMillis: Long,
        pattern: String,
        localeTag: String,
    ): String? =
        tieredNullable(
            api = "formatDateWithPattern",
            capi = { OhosIcuTextPlatformHelper.formatDateWithPattern(utcTimeMillis, pattern, localeTag) },
            kotlin = { OhosLocaleDateTables.formatWithPattern(utcTimeMillis, pattern, localeTag) },
            napi = { callDateFormat3("__date_format", utcTimeMillis, pattern, localeTag) },
        )

    override fun formatDateWithSkeleton(
        utcTimeMillis: Long,
        skeleton: String,
        localeTag: String,
    ): String? {
        val local = OhosLocaleDateTables.formatWithSkeletonLocal(utcTimeMillis, skeleton, localeTag)
        if (local != null) return local
        kLog.w("OhosLocaleRoute: api=formatDateWithSkeleton fallback kotlin->napi skeleton=$skeleton")
        return callDateFormat3("__date_formatSkeleton", utcTimeMillis, skeleton, localeTag)
    }

    override fun parseDate(dateStr: String, pattern: String, localeTag: String): Long? =
        tieredNullable(
            api = "parseDate",
            capi = { OhosIcuTextPlatformHelper.parseDate(dateStr, pattern, localeTag) },
            kotlin = { OhosLocaleDateTables.parseDate(dateStr, pattern, localeTag) },
            napi = { parseDateFromNapi(dateStr, pattern, localeTag) },
        )

    override fun getDateShortDatePattern(localeTag: String): String? =
        tieredNullable(
            api = "getDateShortDatePattern",
            capi = { OhosIcuTextPlatformHelper.getDateShortDatePattern(localeTag) },
            kotlin = { runCatching { OhosLocaleDateTables.shortDatePattern(localeTag) }.getOrNull() },
            napi = { callDateString("__date_getShortDatePattern", localeTag) },
        )

    private data class EnvironmentSnapshot(
        val language: String,
        val script: String,
        val region: String,
        val languageTag: String,
        val isRtl: Boolean,
        val displayDensity: Float,
        val isSystemDarkTheme: Boolean,
        val applicationLanguageTag: String,
        val preferredLanguages: List<OhosPlatformLocale>?,
    )

    private object Environment {
        private val lock = makeSynchronizedObject()
        private val fallback =
            EnvironmentSnapshot(
                language = "zh",
                script = "",
                region = "CN",
                languageTag = "zh-CN",
                isRtl = false,
                displayDensity = 1f,
                isSystemDarkTheme = false,
                applicationLanguageTag = "",
                preferredLanguages = null,
            )
        private var snapshot: EnvironmentSnapshot? = null
        private var dirty = true
        private var generation = 0L

        fun invalidate() {
            synchronized(lock) {
                dirty = true
                generation++
            }
        }

        fun read(): EnvironmentSnapshot {
            val shouldRefresh = synchronized(lock) { dirty }
            if (shouldRefresh) tryRefresh()
            return synchronized(lock) { snapshot ?: fallback }
        }

        fun tryRefresh() {
            napiOrNull {
                val generationAtStart: Long
                val previous: EnvironmentSnapshot?
                synchronized(lock) {
                    generationAtStart = generation
                    previous = snapshot
                }
                val base = previous ?: fallback
                invokeLocaleRefreshOnProvider()
                val language = callGlobalString("__locale_getLanguage") ?: base.language
                val script = callGlobalString("__locale_getScript") ?: base.script
                val region = callGlobalString("__locale_getRegion") ?: base.region
                val languageTag = callGlobalString("__locale_getLanguageTag") ?: base.languageTag
                val isRtl =
                    callGlobalBool("__locale_isRtl")
                        ?: (language == "ar" || language == "he" || language == "fa" || language == "ur")
                val displayDensity =
                    callGlobalString("__display_getDensity")?.toFloatOrNull()?.takeIf { it > 0f }
                        ?: base.displayDensity
                val isSystemDarkTheme =
                    callGlobalString("__theme_getColorMode")?.trim()?.let { it == "0" }
                        ?: base.isSystemDarkTheme
                val applicationLanguageTag =
                    callGlobalString("__locale_getApplicationLanguageTag") ?: ""
                val preferredLanguages = loadPreferredLanguagesFromNapi(languageTag)
                val updated =
                    EnvironmentSnapshot(
                        language = language,
                        script = script,
                        region = region,
                        languageTag = languageTag,
                        isRtl = isRtl,
                        displayDensity = displayDensity,
                        isSystemDarkTheme = isSystemDarkTheme,
                        applicationLanguageTag = applicationLanguageTag,
                        preferredLanguages = preferredLanguages,
                    )
                synchronized(lock) {
                    if (generationAtStart != generation) return@napiOrNull
                    snapshot = updated
                    dirty = false
                }
            }
        }
    }

    private object Results {
        private val lock = makeSynchronizedObject()
        private val values = mutableMapOf<String, Any>()

        fun clear() {
            synchronized(lock) { values.clear() }
        }

        @Suppress("UNCHECKED_CAST")
        fun <T : Any> getOrCompute(key: String, compute: () -> T?): T? {
            synchronized(lock) {
                (values[key] as? T)?.let { return it }
            }
            val computed = compute() ?: return null
            synchronized(lock) {
                if (values.size >= 100) {
                    values.keys.firstOrNull()?.let { values.remove(it) }
                }
                values[key] = computed
            }
            return computed
        }
    }
}

private inline fun <T> napiOrNull(block: () -> T): T? {
    if (!JsEnv.isOnNapiOwnerThread()) return null
    return try {
        block()
    } catch (e: Exception) {
        kLog.w("OhosNapiTextPlatformProvider.napi: ${e.message}")
        null
    }
}

private fun localeTarget(): napi_value? = JsEnv.getLocaleProvider() ?: JsEnv.getGlobal()

private fun invokeLocaleRefreshOnProvider() {
    val target = localeTarget() ?: return
    val func = JsEnv.getNamedProperty(target, "__locale_refreshSystemLocale") ?: return
    JsEnv.callFunction(target, func)
}

private fun callGlobalString(functionName: String): String? {
    val target = localeTarget() ?: return null
    val func = JsEnv.getNamedProperty(target, functionName) ?: return null
    return JsEnv.callFunction(target, func)?.let { JsEnv.getValueStringUtf8(it) }
}

private fun callGlobalBool(functionName: String): Boolean? {
    val target = localeTarget() ?: return null
    val func = JsEnv.getNamedProperty(target, functionName) ?: return null
    return JsEnv.callFunction(target, func)?.let { JsEnv.getValueBool(it) }
}

private fun loadPreferredLanguagesFromNapi(fallbackTag: String): List<OhosPlatformLocale>? {
    val target = localeTarget() ?: return null
    val func = JsEnv.getNamedProperty(target, "__locale_getPreferredLanguages")
    if (func == null) {
        return listOf(parseLanguageTagFallback(fallbackTag))
    }
    val result = JsEnv.callFunction(target, func) ?: return null
    val arrayLength = JsEnv.getArrayLength(result)
    if (arrayLength <= 0) return listOf(parseLanguageTagFallback(fallbackTag))
    val list = mutableListOf<OhosPlatformLocale>()
    for (i in 0 until arrayLength) {
        val item = JsEnv.getElement(result, i) ?: continue
        list.add(
            OhosPlatformLocale(
                languageTag = JsEnv.getNamedProperty(item, "languageTag")
                    ?.let { JsEnv.getValueStringUtf8(it) } ?: fallbackTag,
                language = JsEnv.getNamedProperty(item, "language")
                    ?.let { JsEnv.getValueStringUtf8(it) } ?: "zh",
                script = JsEnv.getNamedProperty(item, "script")
                    ?.let { JsEnv.getValueStringUtf8(it) } ?: "",
                region = JsEnv.getNamedProperty(item, "region")
                    ?.let { JsEnv.getValueStringUtf8(it) } ?: "CN",
                isRtl = JsEnv.getNamedProperty(item, "isRtl")
                    ?.let { JsEnv.getValueBool(it) } ?: false,
            ),
        )
    }
    return list.takeIf { it.isNotEmpty() }
}

private fun parseLanguageTagFromNapi(languageTag: String): OhosPlatformLocale? =
    napiOrNull {
        val target = localeTarget() ?: return@napiOrNull null
        val func = JsEnv.getNamedProperty(target, "__locale_parseLanguageTag") ?: return@napiOrNull null
        val languageTagValue = languageTag.nApiValue() ?: return@napiOrNull null
        val result = JsEnv.callFunction(target, func, languageTagValue) ?: return@napiOrNull null
        OhosPlatformLocale(
            languageTag = JsEnv.getNamedProperty(result, "languageTag")
                ?.let { JsEnv.getValueStringUtf8(it) } ?: languageTag,
            language = JsEnv.getNamedProperty(result, "language")
                ?.let { JsEnv.getValueStringUtf8(it) } ?: "zh",
            script = JsEnv.getNamedProperty(result, "script")
                ?.let { JsEnv.getValueStringUtf8(it) } ?: "",
            region = JsEnv.getNamedProperty(result, "region")
                ?.let { JsEnv.getValueStringUtf8(it) } ?: "CN",
            isRtl = JsEnv.getNamedProperty(result, "isRtl")
                ?.let { JsEnv.getValueBool(it) } ?: false,
        )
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
            if (parts.size > 2) region = parts[2]
        } else {
            region = p1
        }
    }
    val isRtl = language == "ar" || language == "he" || language == "fa" || language == "ur"
    return OhosPlatformLocale(languageTag, language, script, region, isRtl)
}

private fun callDateInt(functionName: String, localeTag: String): Int? =
    napiOrNull {
        val target = localeTarget() ?: return@napiOrNull null
        val func = JsEnv.getNamedProperty(target, functionName) ?: return@napiOrNull null
        val arg = localeTag.nApiValue() ?: return@napiOrNull null
        val result = JsEnv.callFunction(target, func, arg) ?: return@napiOrNull null
        JsEnv.getValueInt32(result)
    }

private fun callDateBool(functionName: String, localeTag: String): Boolean? =
    napiOrNull {
        val target = localeTarget() ?: return@napiOrNull null
        val func = JsEnv.getNamedProperty(target, functionName) ?: return@napiOrNull null
        val arg = localeTag.nApiValue() ?: return@napiOrNull null
        val result = JsEnv.callFunction(target, func, arg) ?: return@napiOrNull null
        JsEnv.getValueBool(result)
    }

private fun callDateString(functionName: String, localeTag: String): String? =
    napiOrNull {
        val target = localeTarget() ?: return@napiOrNull null
        val func = JsEnv.getNamedProperty(target, functionName) ?: return@napiOrNull null
        val arg = localeTag.nApiValue() ?: return@napiOrNull null
        val result = JsEnv.callFunction(target, func, arg) ?: return@napiOrNull null
        JsEnv.getValueStringUtf8(result)
    }

private fun callDateFormat3(
    functionName: String,
    utcTimeMillis: Long,
    patternOrSkeleton: String,
    localeTag: String,
): String? =
    napiOrNull {
        val target = localeTarget() ?: return@napiOrNull null
        val func = JsEnv.getNamedProperty(target, functionName) ?: return@napiOrNull null
        val arg0 = utcTimeMillis.nApiValue() ?: return@napiOrNull null
        val arg1 = patternOrSkeleton.nApiValue() ?: return@napiOrNull null
        val arg2 = localeTag.nApiValue() ?: return@napiOrNull null
        val result = JsEnv.callFunction(target, func, arg0, arg1, arg2) ?: return@napiOrNull null
        JsEnv.getValueStringUtf8(result)
    }

private fun parseDateFromNapi(dateStr: String, pattern: String, localeTag: String): Long? =
    napiOrNull {
        val target = localeTarget() ?: return@napiOrNull null
        val func = JsEnv.getNamedProperty(target, "__date_parse") ?: return@napiOrNull null
        val a = dateStr.nApiValue() ?: return@napiOrNull null
        val b = pattern.nApiValue() ?: return@napiOrNull null
        val c = localeTag.nApiValue() ?: return@napiOrNull null
        val result = JsEnv.callFunction(target, func, a, b, c) ?: return@napiOrNull null
        JsEnv.getValueInt64(result) ?: JsEnv.getValueDouble(result)?.toLong()
    }

private fun loadWeekdayNamesFromNapi(localeTag: String): List<Pair<String, String>>? =
    napiOrNull {
        val target = localeTarget() ?: return@napiOrNull null
        val func = JsEnv.getNamedProperty(target, "__date_weekdayNames") ?: return@napiOrNull null
        val localeValue = localeTag.nApiValue() ?: return@napiOrNull null
        val result = JsEnv.callFunction(target, func, localeValue) ?: return@napiOrNull null
        val fullArr = JsEnv.getNamedProperty(result, "full") ?: return@napiOrNull null
        val shortArr = JsEnv.getNamedProperty(result, "short") ?: return@napiOrNull null
        val n = JsEnv.getArrayLength(fullArr)
        if (n != 7 || JsEnv.getArrayLength(shortArr) != 7) return@napiOrNull null
        (0 until 7).map { i ->
            val f = JsEnv.getElement(fullArr, i)?.let { JsEnv.getValueStringUtf8(it) } ?: ""
            val s = JsEnv.getElement(shortArr, i)?.let { JsEnv.getValueStringUtf8(it) } ?: ""
            f to s
        }
    }

private fun defaultWeekdayNames(): List<Pair<String, String>> = listOf(
    "Monday" to "M", "Tuesday" to "T", "Wednesday" to "W", "Thursday" to "T",
    "Friday" to "F", "Saturday" to "S", "Sunday" to "S",
)

private inline fun icuThenKotlinString(
    api: String,
    capi: () -> String,
    kotlin: () -> String,
): String =
    runCatching {
        capi()
    }.getOrElse { error ->
        kLog.w("OhosLocaleRoute: api=$api fallback icu->kotlin reason=${error.message ?: "exception"}")
        kotlin()
    }

private inline fun <T : Any> icuThenNapiOrNull(
    api: String,
    capi: () -> T,
    napi: () -> T?,
): T? =
    runCatching {
        capi()
    }.getOrElse { error ->
        kLog.w("OhosLocaleRoute: api=$api fallback icu->napi reason=${error.message ?: "exception"}")
        napi()
    }

private inline fun <T> tieredNullable(
    api: String,
    capi: () -> T?,
    kotlin: () -> T?,
    napi: () -> T?,
): T? {
    val icuResult = capi()
    if (icuResult != null) {
        return icuResult
    }
    val kotlinResult = kotlin()
    if (kotlinResult != null) {
        kLog.w("OhosLocaleRoute: api=$api fallback icu->kotlin reason=null")
        return kotlinResult
    }
    kLog.w("OhosLocaleRoute: api=$api fallback icu/kotlin->napi reason=null")
    return napi()
}

private fun capitalizeForDegradation(string: String): String {
    val first = string.first()
    val rest = string.drop(1)
    return first.uppercaseChar().toString() + rest.lowercase()
}

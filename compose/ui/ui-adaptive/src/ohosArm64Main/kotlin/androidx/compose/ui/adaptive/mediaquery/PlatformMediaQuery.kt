/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.mediaquery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.arkui.mediaquery.LocalMediaQueryManager
import androidx.compose.ui.arkui.mediaquery.MediaQueryManager
import androidx.compose.ui.arkui.mediaquery.OhosMediaQueryListener

/**
 * HarmonyOS actual implementation of [PlatformMediaQuery].
 * Delegates to [MediaQueryManager] (in compose/ui/ui) which communicates with
 * the ETS-side MediaQueryProxy via Messenger.
 */
actual class PlatformMediaQuery(
    private val manager: MediaQueryManager
) {
    actual fun matchMediaSync(condition: String): MediaQueryListener {
        val ohosListener = manager.matchMediaSync(condition)
        return OhosMediaQueryListenerWrapper(ohosListener)
    }

    actual fun getListenerCount(): Int = manager.getListenerCount()

    actual fun destroy() {
        manager.destroy()
    }
}

// Adapts OhosMediaQueryListener (compose/ui/ui) to MediaQueryListener (ui-adaptive commonMain).
private class OhosMediaQueryListenerWrapper(
    private val ohosListener: OhosMediaQueryListener
) : MediaQueryListener {
    override val matches: State<Boolean> = ohosListener.matches
    override val media: String = ohosListener.media
    override fun on(type: String, callback: (Boolean) -> Unit) = ohosListener.on(type, callback)
    override fun off(type: String, callback: ((Boolean) -> Unit)?) = ohosListener.off(type, callback)
    override fun destroy() = ohosListener.destroy()
}

// Pre-computed states provided by ProvideMediaQueryLocals to avoid redundant queries.
private val LocalIsLandscapeState = compositionLocalOf<State<Boolean>?> { null }
private val LocalIsDarkModeState = compositionLocalOf<State<Boolean>?> { null }
private val LocalDeviceTypeState = compositionLocalOf<State<DeviceType>?> { null }

/**
 * Returns the [PlatformMediaQuery] singleton for the current composition.
 *
 * The instance is stored in [MediaQueryManager.platformMediaQueryHolder] so it is
 * created only once per manager (i.e. per ComposeArkUIViewContainer) and shared
 * across the entire composition tree. No user-facing initialisation is required.
 */
@Composable
actual fun createMediaQuery(): PlatformMediaQuery {
    val manager = LocalMediaQueryManager.current
    // Fast path: reuse the singleton already stored in the manager.
    @Suppress("UNCHECKED_CAST")
    (manager.platformMediaQueryHolder as? PlatformMediaQuery)?.let { return it }
    // First call for this manager: create and store the singleton.
    val instance = PlatformMediaQuery(manager)
    manager.platformMediaQueryHolder = instance
    return instance
}

/**
 * Remembers a [MediaQueryListener] for [condition].
 *
 * For compound conditions (and/or/not), the condition is parsed into an AST and each
 * leaf feature is queried independently; the results are combined via [derivedStateOf].
 * Simple or unparseable conditions are passed directly to the native API.
 *
 * Units dp/pt are converted to vp before querying (HarmonyOS uses vp).
 */
@Composable
actual fun rememberMediaQuery(
    condition: String,
    onChange: ((matches: Boolean) -> Unit)?
): MediaQueryListener {
    val processedCondition = remember(condition) { convertUnitsToHarmonyOS(condition) }
    val ast = remember(processedCondition) { MediaQueryParser.parse(processedCondition) }

    return if (ast != null && ast !is MediaCondition.Feature) {
        rememberAstQuery(processedCondition, ast, onChange)
    } else {
        rememberSimpleQuery(processedCondition, onChange)
    }
}

/**
 * Handles compound conditions by splitting them into leaf queries and combining results.
 *
 * Each distinct leaf condition gets its own native listener via [rememberSimpleQuery].
 * A [derivedStateOf] over all leaf [matches] states re-evaluates the AST whenever any
 * leaf changes, triggering recomposition automatically.
 *
 * Note: [onChange] is invoked directly in the Composable body (guarded by a prev-value
 * check) rather than inside a side-effect block. This is intentional for simplicity but
 * means the callback fires during recomposition — callers should not mutate state inside it.
 */
@Composable
private fun rememberAstQuery(
    condition: String,
    ast: MediaCondition,
    onChange: ((matches: Boolean) -> Unit)?
): MediaQueryListener {
    val leafConditions = remember(condition) { collectLeafConditions(ast).distinct() }
    val leafListeners = leafConditions.map { it to rememberSimpleQuery(it, null) }
    val leafMatchesMap = remember(leafListeners) {
        leafListeners.associate { (cond, listener) -> cond to listener.matches }
    }
    val manualMatches = remember(leafMatchesMap) {
        derivedStateOf { evaluateAst(ast, leafMatchesMap) }
    }
    val prevMatches = remember { mutableStateOf(manualMatches.value) }
    if (prevMatches.value != manualMatches.value) {
        prevMatches.value = manualMatches.value
        onChange?.invoke(manualMatches.value)
    }
    return remember(manualMatches) { ManualMediaQueryListener(condition, manualMatches) }
}

// Collects all leaf Feature nodes from the AST as condition strings.
private fun collectLeafConditions(node: MediaCondition): List<String> = when (node) {
    is MediaCondition.Feature -> listOf(featureToConditionString(node))
    is MediaCondition.And -> collectLeafConditions(node.left) + collectLeafConditions(node.right)
    is MediaCondition.Or -> collectLeafConditions(node.left) + collectLeafConditions(node.right)
    is MediaCondition.Not -> collectLeafConditions(node.condition)
}

// Converts a Feature AST node back to a condition string suitable for the native API.
private fun featureToConditionString(feature: MediaCondition.Feature): String =
    if (feature.operator == ":") "(${feature.name}: ${feature.value})"
    else "(${feature.name} ${feature.operator} ${feature.value})"

// Recursively evaluates the AST using the current match state of each leaf.
private fun evaluateAst(node: MediaCondition, leafMap: Map<String, State<Boolean>>): Boolean =
    when (node) {
        is MediaCondition.Feature -> leafMap[featureToConditionString(node)]?.value ?: false
        is MediaCondition.And -> evaluateAst(node.left, leafMap) && evaluateAst(node.right, leafMap)
        is MediaCondition.Or -> evaluateAst(node.left, leafMap) || evaluateAst(node.right, leafMap)
        is MediaCondition.Not -> !evaluateAst(node.condition, leafMap)
    }

/**
 * Passes [condition] directly to the native API via [createMediaQuery].
 *
 * Two [DisposableEffect]s are used intentionally:
 *   1. Keyed on [onChange] — re-registers the callback when the lambda reference changes.
 *   2. Keyed on [listener] — destroys the listener (decrement ref-count) when it leaves composition.
 */
@Composable
private fun rememberSimpleQuery(
    condition: String,
    onChange: ((matches: Boolean) -> Unit)?
): MediaQueryListener {
    val mediaQuery = createMediaQuery()
    val listener = remember(condition) { mediaQuery.matchMediaSync(condition) }

    DisposableEffect(onChange) {
        onChange?.let { listener.on("change", it) }
        onDispose { onChange?.let { listener.off("change", it) } }
    }
    DisposableEffect(listener) {
        onDispose { listener.destroy() }
    }
    return listener
}

// No-op listener returned for compound conditions; matches is driven by derivedStateOf.
private class ManualMediaQueryListener(
    override val media: String,
    override val matches: State<Boolean>
) : MediaQueryListener {
    override fun on(type: String, callback: (Boolean) -> Unit) {}
    override fun off(type: String, callback: ((Boolean) -> Unit)?) {}
    override fun destroy() {}
}

/**
 * Pre-computes common states (landscape, dark-mode, device-type) for the subtree so
 * that [rememberIsLandscape], [rememberIsDarkMode], and [rememberDeviceType] return
 * cached values without creating extra listeners.
 *
 * This is an optional performance optimisation. The quick-access functions work
 * correctly without it — they simply create their own listeners on first use.
 * [PlatformMediaQuery] is always a per-manager singleton regardless of whether
 * this function is called.
 */
@Composable
actual fun ProvideMediaQueryLocals(content: @Composable () -> Unit) {
    val isLandscape = rememberMediaQuery("(orientation: landscape)").matches
    val isDarkMode = rememberMediaQuery("(dark-mode: true)").matches
    val deviceType = rememberDeviceTypeInternal()

    CompositionLocalProvider(
        LocalIsLandscapeState provides isLandscape,
        LocalIsDarkModeState provides isDarkMode,
        LocalDeviceTypeState provides deviceType,
        content = content
    )
}

@Composable
actual fun rememberIsLandscape(): State<Boolean> =
    LocalIsLandscapeState.current ?: rememberMediaQuery("(orientation: landscape)").matches

@Composable
actual fun rememberIsDarkMode(): State<Boolean> =
    LocalIsDarkModeState.current ?: rememberMediaQuery("(dark-mode: true)").matches

@Composable
actual fun rememberDeviceType(): State<DeviceType> =
    LocalDeviceTypeState.current ?: rememberDeviceTypeInternal()

@Composable
private fun rememberDeviceTypeInternal(): State<DeviceType> {
    val phoneListener    = rememberMediaQuery("(device-type: phone)")
    val tabletListener   = rememberMediaQuery("(device-type: tablet)")
    val twoInOneListener = rememberMediaQuery("(device-type: 2in1)")
    val tvListener       = rememberMediaQuery("(device-type: tv)")
    val carListener      = rememberMediaQuery("(device-type: car)")
    val wearableListener = rememberMediaQuery("(device-type: wearable)")

    return remember(phoneListener, tabletListener, twoInOneListener,
                    tvListener, carListener, wearableListener) {
        derivedStateOf {
            when {
                phoneListener.matches.value    -> DeviceType.PHONE
                tabletListener.matches.value   -> DeviceType.TABLET
                twoInOneListener.matches.value -> DeviceType.TWO_IN_ONE
                tvListener.matches.value       -> DeviceType.TV
                carListener.matches.value      -> DeviceType.CAR
                wearableListener.matches.value -> DeviceType.WEARABLE
                else                           -> DeviceType.DEFAULT
            }
        }
    }
}

// Converts dp/pt units to vp for HarmonyOS compatibility (Android/iOS use dp/pt; HarmonyOS uses vp).
private fun convertUnitsToHarmonyOS(condition: String): String =
    condition.replace(Regex("""(dp|pt)\b"""), "vp")

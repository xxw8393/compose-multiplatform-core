/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.mediaquery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State

/** Corresponds to HarmonyOS device-type values. */
@Immutable
enum class DeviceType(val value: String) {
    DEFAULT("default"),
    PHONE("phone"),
    TABLET("tablet"),
    TV("tv"),
    CAR("car"),
    WEARABLE("wearable"),
    TWO_IN_ONE("2in1");

    companion object {
        fun fromString(value: String): DeviceType =
            entries.find { it.value == value } ?: DEFAULT
    }
}

/** Corresponds to HarmonyOS orientation values. */
@Immutable
enum class Orientation(val value: String) {
    PORTRAIT("portrait"),
    LANDSCAPE("landscape");

    companion object {
        fun fromString(value: String): Orientation =
            entries.find { it.value == value } ?: PORTRAIT
    }
}

/**
 * Handle returned by [rememberMediaQuery]. Observe [matches] for reactive UI updates.
 * Call [destroy] when the listener is no longer needed (handled automatically by
 * [rememberMediaQuery] via DisposableEffect).
 */
interface MediaQueryListener {
    val matches: State<Boolean>
    val media: String
    fun on(type: String = "change", callback: (Boolean) -> Unit)
    fun off(type: String = "change", callback: ((Boolean) -> Unit)? = null)
    fun destroy()
}

/** Platform-specific media query backend. Obtain via [createMediaQuery]. */
expect class PlatformMediaQuery {
    fun matchMediaSync(condition: String): MediaQueryListener
    fun getListenerCount(): Int
    fun destroy()
}

/** Returns the [PlatformMediaQuery] for the current composition. */
@Composable
expect fun createMediaQuery(): PlatformMediaQuery

/**
 * Remembers a [MediaQueryListener] that tracks whether [condition] is currently matched.
 *
 * [onChange] is called whenever the match state changes. The listener is automatically
 * destroyed when it leaves the composition.
 *
 * Example:
 * ```kotlin
 * val listener = rememberMediaQuery("(orientation: landscape)")
 * if (listener.matches.value) { LandscapeLayout() } else { PortraitLayout() }
 * ```
 */
@Composable
expect fun rememberMediaQuery(
    condition: String,
    onChange: ((matches: Boolean) -> Unit)? = null
): MediaQueryListener

/** Returns a [State] that is true when the device is in landscape orientation. */
@Composable
expect fun rememberIsLandscape(): State<Boolean>

/** Returns a [State] that is true when the system is in dark mode. */
@Composable
expect fun rememberIsDarkMode(): State<Boolean>

/** Returns a [State] holding the current [DeviceType]. */
@Composable
expect fun rememberDeviceType(): State<DeviceType>

/**
 * Provides a shared [PlatformMediaQuery] instance and pre-computes common states
 * (landscape, dark-mode, device-type) for the subtree.
 *
 * Should be called near the root of the composition, e.g.:
 * ```kotlin
 * ProvideMediaQueryLocals {
 *     App()
 * }
 * ```
 */
@Composable
expect fun ProvideMediaQueryLocals(content: @Composable () -> Unit)

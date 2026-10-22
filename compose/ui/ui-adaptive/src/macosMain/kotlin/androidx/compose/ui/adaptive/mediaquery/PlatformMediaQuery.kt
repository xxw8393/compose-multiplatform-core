/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.mediaquery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/**
 * macOS stub — full implementation not required for this platform at this time. All queries return
 * matches = false.
 */
actual class PlatformMediaQuery {
    actual fun matchMediaSync(condition: String): MediaQueryListener =
        StubMediaQueryListener(condition)

    actual fun getListenerCount(): Int = 0

    actual fun destroy() {}
}

private class StubMediaQueryListener(override val media: String) : MediaQueryListener {
    override val matches: State<Boolean> = mutableStateOf(false)

    override fun on(type: String, callback: (Boolean) -> Unit) {}

    override fun off(type: String, callback: ((Boolean) -> Unit)?) {}

    override fun destroy() {}
}

@Composable actual fun createMediaQuery(): PlatformMediaQuery = remember { PlatformMediaQuery() }

@Composable
actual fun rememberMediaQuery(
    condition: String,
    onChange: ((matches: Boolean) -> Unit)?,
): MediaQueryListener = remember(condition) { StubMediaQueryListener(condition) }

@Composable actual fun rememberIsLandscape(): State<Boolean> = remember { mutableStateOf(false) }

@Composable actual fun rememberIsDarkMode(): State<Boolean> = remember { mutableStateOf(false) }

@Composable
actual fun rememberDeviceType(): State<DeviceType> = remember { mutableStateOf(DeviceType.DEFAULT) }

@Composable
actual fun ProvideMediaQueryLocals(content: @Composable () -> Unit) {
    content()
}

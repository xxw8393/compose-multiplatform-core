/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(ExperimentalComposeUiApi::class)

package androidx.compose.foundation.internal

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.text.AnnotatedString

internal actual suspend fun ClipEntry.readText(): String? {
    // OHOS ClipEntry currently supports plain text only.
    return getPlainText()?.takeIf { it.isNotEmpty() }
}

internal actual suspend fun ClipEntry.readAnnotatedString(): AnnotatedString? {
    return readText()?.let { AnnotatedString(it) }
}

internal actual fun AnnotatedString?.toClipEntry(): ClipEntry? {
    val text = this?.text ?: return null
    if (text.isEmpty()) return null
    return ClipEntry.withPlainText(text)
}

internal actual fun ClipEntry?.hasText(): Boolean {
    val entry = this ?: return false
    return entry.hasPlainText() && !entry.getPlainText().isNullOrEmpty()
}

internal actual fun Clipboard.isReadSupported(): Boolean = true
internal actual fun Clipboard.isWriteSupported(): Boolean = true

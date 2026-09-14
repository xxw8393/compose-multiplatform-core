/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(
    androidx.compose.runtime.ExperimentalComposeApi::class,
    androidx.compose.runtime.InternalComposeApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class
)
package androidx.compose.ui.platform

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.AnnotatedString
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import org.jetbrains.skia.ExternalSymbolName

/**
 * Opaque handle for the OHOS system pasteboard (ArkUI via `skikobridge_napi_clipboard_*`).
 * Prefer [Clipboard] / [ClipboardManager]; this exists for API parity with other platforms
 * (iOS → [platform.UIKit.UIPasteboard], Desktop → AWT clipboard).
 */
actual class NativeClipboard private constructor() {
    companion object {
        val system: NativeClipboard = NativeClipboard()
    }
}

@OptIn(ExperimentalForeignApi::class)
@ExternalSymbolName("skikobridge_napi_clipboard_set_text")
private external fun skikobridge_napi_clipboard_set_text(text: CPointer<ByteVar>)

@OptIn(ExperimentalForeignApi::class)
@ExternalSymbolName("skikobridge_napi_clipboard_get_text")
private external fun skikobridge_napi_clipboard_get_text(): CPointer<ByteVar>?

@ExternalSymbolName("skikobridge_napi_clipboard_has_text")
private external fun skikobridge_napi_clipboard_has_text(): Boolean

@OptIn(ExperimentalForeignApi::class)
private object OhosSystemClipboard {
    fun setText(text: String) {
        try {
            memScoped {
                skikobridge_napi_clipboard_set_text(text.cstr.ptr)
            }
        } catch (_: Exception) {
        }
    }

    fun getText(): String? =
        try {
            skikobridge_napi_clipboard_get_text()?.toKString()
        } catch (_: Exception) {
            null
        }

    fun hasText(): Boolean =
        try {
            skikobridge_napi_clipboard_has_text()
        } catch (_: Exception) {
            false
        }
}

internal class OhosPlatformClipboard internal constructor() : Clipboard {
    // In-app fallback cache: on some devices pasteboard read may fail intermittently
    // (Invalid raw data size:0 / napi failed:3). Cache keeps copy→paste working in-app.
    private var cachedPlainText: String? = null

    override suspend fun getClipEntry(): ClipEntry? {
        val systemText = OhosSystemClipboard.getText()
        if (!systemText.isNullOrEmpty()) {
            cachedPlainText = systemText
            return ClipEntry.withPlainText(systemText)
        }
        val cached = cachedPlainText
        return if (!cached.isNullOrEmpty()) {
            ClipEntry.withPlainText(cached)
        } else {
            null
        }
    }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        if (clipEntry == null) {
            cachedPlainText = null
            OhosSystemClipboard.setText("")
        } else {
            val text = clipEntry.getPlainText() ?: ""
            cachedPlainText = text
            OhosSystemClipboard.setText(text)
        }
    }

    override val nativeClipboard: NativeClipboard
        get() = NativeClipboard.system
}

@Suppress("DEPRECATION")
private class OhosPlatformClipboardManager : ClipboardManager {
    private val clipboard = OhosPlatformClipboard()

    override fun getText(): AnnotatedString? =
        OhosSystemClipboard.getText()?.let(::AnnotatedString)

    override fun setText(annotatedString: AnnotatedString) {
        OhosSystemClipboard.setText(annotatedString.text)
    }

    override fun hasText(): Boolean = OhosSystemClipboard.hasText()

    override fun getClip(): ClipEntry? =
        OhosSystemClipboard.getText()?.let(ClipEntry::withPlainText)

    override fun setClip(clipEntry: ClipEntry?) {
        OhosSystemClipboard.setText(clipEntry?.getPlainText().orEmpty())
    }

    override val nativeClipboard: NativeClipboard
        get() = clipboard.nativeClipboard
}

@Suppress("DEPRECATION")
internal actual fun createPlatformClipboardManager(): ClipboardManager =
    OhosPlatformClipboardManager()

internal actual fun createPlatformClipboard(): Clipboard = OhosPlatformClipboard()

actual class ClipEntry
@ExperimentalComposeUiApi
internal constructor() {

    actual val clipMetadata: ClipMetadata
        get() = ClipMetadata.empty()

    internal var getPlainTextLambda: () -> String? = { null }
    internal var hasPlainText: Boolean = false

    @ExperimentalComposeUiApi
    fun getPlainText(): String? = getPlainTextLambda.invoke()

    @ExperimentalComposeUiApi
    fun hasPlainText(): Boolean = hasPlainText

    companion object {
        @ExperimentalComposeUiApi
        fun withPlainText(text: String): ClipEntry = ClipEntry().apply {
            getPlainTextLambda = { text }
            hasPlainText = true
        }
    }
}

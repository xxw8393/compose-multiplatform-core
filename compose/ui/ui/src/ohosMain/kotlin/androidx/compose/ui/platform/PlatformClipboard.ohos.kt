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
import org.jetbrains.skiko.IClipboardProxy
import org.jetbrains.skiko.PlatformProxy


//region Ohos Code
actual class NativeClipboard
@ExperimentalComposeUiApi
internal constructor(
    internal val proxy: IClipboardProxy?
)

internal class OhosPlatformClipboard internal constructor() : Clipboard {
    // In-app fallback cache: on some devices `pasteboard.getDataSync().getPrimaryText()` may fail
    // intermittently (see logs: Invalid raw data size:0 / napi failed:3). This cache guarantees
    // copy->paste within the same app works even if system pasteboard read fails.
    private var cachedPlainText: String? = null

    override suspend fun getClipEntry(): ClipEntry? {
        cachedPlainText?.let { cached ->
            if (cached.isNotEmpty()) {
                return ClipEntry.withPlainText(cached)
            }
        }
        val text = PlatformProxy.clipboardProxy?.getText()
        if (text.isNullOrEmpty()) return null
        cachedPlainText = text
        return ClipEntry.withPlainText(text)
    }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        if (clipEntry == null) {
            // No explicit clear API on Skiko clipboard yet; set empty string to behave like empty.
            cachedPlainText = null
            PlatformProxy.clipboardProxy?.setText("")
        } else {
            val text = clipEntry.getPlainText() ?: ""
            cachedPlainText = text
            PlatformProxy.clipboardProxy?.setText(text)
        }
    }

    override val nativeClipboard: NativeClipboard
        get() = NativeClipboard(PlatformProxy.clipboardProxy)
}

@Suppress("DEPRECATION")
private class OhosPlatformClipboardManager : ClipboardManager {
    private val clipboard = OhosPlatformClipboard()

    override fun getText(): AnnotatedString? {
        val text = PlatformProxy.clipboardProxy?.getText() ?: return null
        return AnnotatedString(text)
    }

    override fun setText(annotatedString: AnnotatedString) {
        PlatformProxy.clipboardProxy?.setText(annotatedString.text)
    }

    override fun hasText(): Boolean = PlatformProxy.clipboardProxy?.hasText() == true

    override fun getClip(): ClipEntry? {
        val text = PlatformProxy.clipboardProxy?.getText() ?: return null
        return ClipEntry.withPlainText(text)
    }

    override fun setClip(clipEntry: ClipEntry?) {
        PlatformProxy.clipboardProxy?.setText(clipEntry?.getPlainText() ?: "")
    }

    override val nativeClipboard: NativeClipboard
        get() = clipboard.nativeClipboard
}

@Suppress("DEPRECATION")
internal actual fun createPlatformClipboardManager(): ClipboardManager {
    return OhosPlatformClipboardManager()
}

internal actual fun createPlatformClipboard(): Clipboard {
    return OhosPlatformClipboard()
}

actual class ClipEntry
@ExperimentalComposeUiApi
internal constructor() {

    actual val clipMetadata: ClipMetadata
        get() = TODO("ClipMetadata is not implemented. Consider using nativeClipboard")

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
//endregion

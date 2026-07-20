/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.AnnotatedString

actual class NativeClipboard internal constructor()

private object LinuxClipboardState {
    var text: String? = null
}

@Suppress("DEPRECATION")
private class LinuxPlatformClipboardManager : ClipboardManager {
    override fun getText(): AnnotatedString? = LinuxClipboardState.text?.let { AnnotatedString(it) }

    override fun setText(annotatedString: AnnotatedString) {
        LinuxClipboardState.text = annotatedString.text
    }

    override fun hasText(): Boolean = !LinuxClipboardState.text.isNullOrEmpty()

    override fun getClip(): ClipEntry? = LinuxClipboardState.text?.let { ClipEntry.withPlainText(it) }

    override fun setClip(clipEntry: ClipEntry?) {
        LinuxClipboardState.text = clipEntry?.getPlainText()
    }

    override val nativeClipboard: NativeClipboard
        get() = NativeClipboard()
}

private class LinuxPlatformClipboard : Clipboard {
    override suspend fun getClipEntry(): ClipEntry? =
        LinuxClipboardState.text?.let { ClipEntry.withPlainText(it) }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        LinuxClipboardState.text = clipEntry?.getPlainText()
    }

    override val nativeClipboard: NativeClipboard
        get() = NativeClipboard()
}

@Suppress("DEPRECATION")
internal actual fun createPlatformClipboardManager(): ClipboardManager = LinuxPlatformClipboardManager()

internal actual fun createPlatformClipboard(): Clipboard = LinuxPlatformClipboard()

actual class ClipEntry internal constructor() {
    actual val clipMetadata: ClipMetadata
        get() = TODO("ClipMetadata is not implemented. Consider using nativeClipboard")

    internal var plainText: String? = null

    @ExperimentalComposeUiApi
    fun getPlainText(): String? = plainText

    companion object {
        @ExperimentalComposeUiApi
        fun withPlainText(text: String): ClipEntry = ClipEntry().apply {
            plainText = text
        }
    }
}

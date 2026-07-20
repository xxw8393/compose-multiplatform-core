/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.arkui.messenger.Messenger
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell

private const val TAG = "AppIconProvider"
private const val MESSAGE_TYPE = "compose.ui:getAppIconPath"

public object AppIconProvider {
    private var cachedBitmap: ImageBitmap? = null
    private var messenger: Messenger? = null

    internal fun updateMessenger(messenger: Messenger) {
        this.messenger = messenger
    }

    public val currentBitmap: ImageBitmap?
        get() = cachedBitmap

    public val currentPainter: Painter?
        get() = cachedBitmap?.let(::BitmapPainter)

    public fun getAppIconPainter(): Painter? {
        return currentPainter ?: getAppIconBitmap()?.let(::BitmapPainter)
    }

    public fun getAppIconBitmap(): ImageBitmap? {
        cachedBitmap?.let { return it }
        val iconPath = resolveIconCachePath() ?: return null
        val bitmap = decodeIconBitmap(iconPath) ?: return null
        cachedBitmap = bitmap
        return bitmap
    }

    private fun resolveIconCachePath(): String? {
        val path = messenger?.send(MESSAGE_TYPE, "")?.trim().orEmpty()
        return if (path.isEmpty()) null else path
    }

    private fun decodeIconBitmap(iconCachePath: String): ImageBitmap? {
        return runCatching {
            val rgbaBytes = readFileBytes(iconCachePath) ?: return@runCatching null
            if (rgbaBytes.size < 8) return@runCatching null

            val width = readInt32LittleEndian(rgbaBytes, 0)
            val height = readInt32LittleEndian(rgbaBytes, 4)
            val expectedPixelSize = width * height * 4
            if (width <= 0 || height <= 0 || rgbaBytes.size - 8 < expectedPixelSize) {
                return@runCatching null
            }

            // ArkTS pixelMap.readPixelsToBufferSync writes bytes in RGBA_8888 straight-alpha order.
            // Explicitly use makeS32 (RGBA_8888) + UNPREMUL to avoid:
            //   1. Channel swap: Skia N32 is BGRA on most platforms, which would flip R and B.
            //   2. Alpha error: straight-alpha bytes incorrectly declared as PREMUL darken edges.
            val bitmap = Bitmap()
            val info = ImageInfo.makeS32(width, height, ColorAlphaType.UNPREMUL)
            bitmap.allocPixels(info)
            bitmap.installPixels(
                info,
                rgbaBytes.copyOfRange(8, 8 + expectedPixelSize),
                width * 4
            )
            bitmap.setImmutable()
            bitmap.asComposeImageBitmap()
        }.onFailure { e ->
            println("$TAG: decodeIconBitmap failed path=$iconCachePath error=${e.message}")
        }.getOrNull()
    }

    private fun readInt32LittleEndian(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun readFileBytes(path: String): ByteArray? {
        val file = fopen(path, "rb") ?: return null
        try {
            fseek(file, 0, SEEK_END)
            val size = ftell(file).toInt()
            fseek(file, 0, SEEK_SET)
            if (size <= 0) return null

            val buffer = ByteArray(size)
            val readSize = buffer.usePinned { pinned ->
                fread(pinned.addressOf(0), 1u, size.toULong(), file).toInt()
            }
            return if (readSize == size) buffer else null
        } finally {
            fclose(file)
        }
    }

    public fun reset() {
        cachedBitmap = null
    }
}

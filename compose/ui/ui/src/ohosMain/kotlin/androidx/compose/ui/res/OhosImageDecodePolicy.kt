/*
 * Copyright (c) 2026 Eazytec. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.res

/** Encoded static image container kind (GIF excluded from YUV path). */
internal enum class OhosEncodedImageKind {
    JPEG,
    WEBP,
    PNG,
    HEIF,
    GIF,
    UNKNOWN,
}

/** Pixel storage target for native DMA decode. */
internal enum class OhosPixelStorageTarget {
    /** NV21 + DMA for opaque static images. */
    YUV_NV21_DMA,
    /** RGBA8888 + DMA when alpha is required. */
    RGBA_DMA,
    /** Skia soft decode only. */
    SKIA_RGBA,
}

internal object OhosImageDecodePolicy {
    fun detectEncodedKind(bytes: ByteArray): OhosEncodedImageKind {
        if (bytes.size < 12) return OhosEncodedImageKind.UNKNOWN
        if (isJpeg(bytes)) return OhosEncodedImageKind.JPEG
        if (isPng(bytes)) return OhosEncodedImageKind.PNG
        if (isWebp(bytes)) return OhosEncodedImageKind.WEBP
        if (isGif(bytes)) return OhosEncodedImageKind.GIF
        if (isHeif(bytes)) return OhosEncodedImageKind.HEIF
        return OhosEncodedImageKind.UNKNOWN
    }

    /**
     * Returns true when the encoded bytes represent an image without meaningful alpha for YUV.
     * GIF is always treated as non-opaque for YUV (caller uses Skia path).
     */
    fun isOpaque(bytes: ByteArray, kind: OhosEncodedImageKind = detectEncodedKind(bytes)): Boolean {
        return when (kind) {
            OhosEncodedImageKind.JPEG -> true
            OhosEncodedImageKind.PNG -> isOpaquePng(bytes)
            OhosEncodedImageKind.WEBP -> isOpaqueWebp(bytes)
            OhosEncodedImageKind.HEIF -> true // best-effort; native decode may still fallback
            OhosEncodedImageKind.GIF -> false
            OhosEncodedImageKind.UNKNOWN -> false
        }
    }

    fun resolveStorageTarget(
        bytes: ByteArray,
        kind: OhosEncodedImageKind = detectEncodedKind(bytes),
        nativeDecodeEnabled: Boolean,
        preferYuv: Boolean,
    ): OhosPixelStorageTarget {
        if (!nativeDecodeEnabled) return OhosPixelStorageTarget.SKIA_RGBA
        if (kind == OhosEncodedImageKind.GIF) return OhosPixelStorageTarget.SKIA_RGBA
        if (kind == OhosEncodedImageKind.UNKNOWN) return OhosPixelStorageTarget.SKIA_RGBA
        return if (preferYuv && isOpaque(bytes, kind)) {
            OhosPixelStorageTarget.YUV_NV21_DMA
        } else {
            OhosPixelStorageTarget.RGBA_DMA
        }
    }

    fun supportsYuvPath(kind: OhosEncodedImageKind): Boolean =
        kind == OhosEncodedImageKind.JPEG ||
            kind == OhosEncodedImageKind.WEBP ||
            kind == OhosEncodedImageKind.PNG ||
            kind == OhosEncodedImageKind.HEIF

    private fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()

    private fun isPng(bytes: ByteArray): Boolean =
        bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()

    private fun isWebp(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()

    private fun isGif(bytes: ByteArray): Boolean =
        bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()

    private fun isHeif(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val ftyp = bytes.copyOfRange(4, 8)
        if (!ftyp.contentEquals("ftyp".encodeToByteArray())) return false
        val brand = bytes.copyOfRange(8, 12)
        return brand.contentEquals("heic".encodeToByteArray()) ||
            brand.contentEquals("heix".encodeToByteArray()) ||
            brand.contentEquals("mif1".encodeToByteArray()) ||
            brand.contentEquals("avif".encodeToByteArray())
    }

    private fun isOpaquePng(bytes: ByteArray): Boolean {
        if (!isPng(bytes) || bytes.size < 26) return false
        var offset = 8
        while (offset + 12 <= bytes.size) {
            val chunkLen = readUInt32Be(bytes, offset)
            val type = bytes.copyOfRange(offset + 4, offset + 8)
            if (type.contentEquals("IHDR".encodeToByteArray())) {
                if (chunkLen >= 13 && offset + 8 + 9 < bytes.size) {
                    val colorType = bytes[offset + 8 + 9].toInt() and 0xFF
                    return when (colorType) {
                        4, 6 -> false // gray+alpha, rgba
                        3 -> !hasPngTrnsChunk(bytes)
                        else -> !hasPngTrnsChunk(bytes)
                    }
                }
                return false
            }
            if (type.contentEquals("IEND".encodeToByteArray())) break
            offset += 12 + chunkLen
        }
        return false
    }

    private fun hasPngTrnsChunk(bytes: ByteArray): Boolean {
        var offset = 8
        while (offset + 12 <= bytes.size) {
            val chunkLen = readUInt32Be(bytes, offset)
            val type = bytes.copyOfRange(offset + 4, offset + 8)
            if (type.contentEquals("tRNS".encodeToByteArray())) return true
            if (type.contentEquals("IEND".encodeToByteArray())) break
            offset += 12 + chunkLen
        }
        return false
    }

    private fun isOpaqueWebp(bytes: ByteArray): Boolean {
        if (!isWebp(bytes)) return false
        if (bytes.size >= 21 &&
            bytes[12] == 'V'.code.toByte() &&
            bytes[13] == 'P'.code.toByte() &&
            bytes[14] == '8'.code.toByte() &&
            bytes[15] == 'X'.code.toByte()
        ) {
            val flags = bytes[20].toInt() and 0xFF
            return (flags and 0x10) == 0 // alpha flag
        }
        return true
    }

    private fun readUInt32Be(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return 0
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }
}

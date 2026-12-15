/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaImageOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Use the blocking Skiko decoder on background workers when the FFRT API is unavailable. */
internal object OhosPackagedDecodeScheduler {
    private val rawFile = Semaphore(RAW_FILE_DECODE_LIMIT)
    private val media = Semaphore(MEDIA_DECODE_LIMIT)
    private val flights = OhosDecodeFlightRegistry<String, ImageBitmap?>()

    internal suspend fun decode(input: OhosPackagedDecode): ImageBitmap? =
        flights.decodeOnce(input.cacheKey) {
            val permits = if (input.mediaResId == null) rawFile else media
            permits.withPermit { input.cached() ?: decodeUncached(input) }
        }

    private suspend fun decodeUncached(input: OhosPackagedDecode): ImageBitmap? {
        // A cancelled dispatcher switch can discard the return value after the worker finishes.
        // Keep ownership until the UI thread has published the bitmap.
        var owned: ImageBitmap? = null
        try {
            runOnDecodeDefault { owned = input.decodeBlocking() }
            val bitmap = owned ?: return null
            return input.publish(bitmap).also { owned = null }
        } finally {
            owned?.asSkiaImageOrNull()?.close()
        }
    }
}

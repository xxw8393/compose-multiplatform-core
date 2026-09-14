/*
 * Copyright 2026 Eazytec Co., Ltd.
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

import androidx.compose.ui.interop.OhosTrace

/** Image decode HiTrace hooks (Skia / DMA paths). */
internal object OhosImageDecodeTrace {
    fun decodeStart(path: String, width: Int = -1, height: Int = -1) {
        OhosTrace.traceSync("compose:image:decode:start") {
            OhosTrace.traceValue("compose:image:decode:path", path.hashCode().toLong())
            if (width > 0) OhosTrace.traceValue("compose:image:decode:target_width", width.toLong())
            if (height > 0) OhosTrace.traceValue("compose:image:decode:target_height", height.toLong())
        }
    }

    fun decodeSuccess(path: String, width: Int, height: Int, usedDma: Boolean) {
        OhosTrace.tracePoint("compose:image:decode:success")
        OhosTrace.traceValue("compose:image:decode:width", width.toLong())
        OhosTrace.traceValue("compose:image:decode:height", height.toLong())
        OhosTrace.traceValue("compose:image:decode:used_dma", if (usedDma) 1L else 0L)
        OhosTrace.traceValue("compose:image:decode:path", path.hashCode().toLong())
    }

    fun decodeFail(path: String, reason: String) {
        OhosTrace.tracePoint("compose:image:decode:fail")
        OhosTrace.traceValue("compose:image:decode:path", path.hashCode().toLong())
        OhosTrace.traceValue("compose:image:decode:reason", reason.hashCode().toLong())
    }

    fun dmaStage(stage: String) {
        OhosTrace.tracePoint("compose:image:decode:$stage")
    }

    fun yuvStart(path: String, targetWidth: Int, targetHeight: Int) {
        OhosTrace.tracePoint("compose:image:decode:yuv")
        OhosTrace.traceValue("compose:image:decode:path", path.hashCode().toLong())
        if (targetWidth > 0) OhosTrace.traceValue("compose:image:decode:target_width", targetWidth.toLong())
        if (targetHeight > 0) OhosTrace.traceValue("compose:image:decode:target_height", targetHeight.toLong())
    }

    fun yuvSuccess(path: String, width: Int, height: Int) {
        OhosTrace.tracePoint("compose:image:decode:yuv_success")
        OhosTrace.traceValue("compose:image:decode:width", width.toLong())
        OhosTrace.traceValue("compose:image:decode:height", height.toLong())
        OhosTrace.traceValue("compose:image:decode:path", path.hashCode().toLong())
    }

    fun fallback(path: String, reason: String) {
        OhosTrace.tracePoint("compose:image:decode:fallback")
        OhosTrace.traceValue("compose:image:decode:path", path.hashCode().toLong())
        OhosTrace.traceValue("compose:image:decode:reason", reason.hashCode().toLong())
    }
}

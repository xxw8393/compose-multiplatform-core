/*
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

package androidx.compose.ui.platform

import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.graphics.GpuImageBitmapDrawGate
import androidx.compose.ui.graphics.GpuImageBitmapSessionBinding
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.graphics.gpuSessionBinding
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.res.OhosImageLoadConfig
import androidx.compose.ui.res.OhosSessionBoundImageBitmap
import androidx.compose.ui.res.OhosSessionBoundImageReloadScheduler
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import kotlin.concurrent.Volatile

/**
 * Draw-time guard for session-bound no-copy [ImageBitmap] (OHOS DMA).
 * Skips stale GPU textures and schedules async reload — never sync-decodes on the draw thread.
 */
internal object SkiaNativeGpuImageBitmapDrawGate {
    @Volatile
    private var installed = false

    private val installLock = platformLockObject()
    private val lock = platformLockObject()
    /** Per-controller stale recovery scheduled this frame; cleared in [onFrameSessionPrepared]. */
    private val staleRecoveryScheduledControllerIds = mutableSetOf<String>()

    fun installIfNeeded() {
        synchronized(installLock) {
            if (installed) return
            installed = true
            GpuImageBitmapDrawGate.validateBeforeDraw = ::validateBeforeDraw
            GpuImageBitmapDrawGate.resolveForNoCopyDrawAtomically = ::resolveForNoCopyDrawAtomically
        }
    }

    /** Called from [SelfRenderBackendHooks.prepareFrameSession] before each draw frame. */
    internal fun onFrameSessionPrepared(controllerId: String) {
        synchronized(lock) {
            staleRecoveryScheduledControllerIds.remove(controllerId)
        }
    }

    private fun resolveForNoCopyDrawAtomically(image: ImageBitmap): ImageBitmap? {
        if (image is OhosSessionBoundImageBitmap) {
            return image.resolveDelegateForNoCopyDrawOrNull()
        }
        if (!validateBeforeDraw(image)) return null
        return GpuImageBitmapDrawGate.resolveForDraw?.invoke(image) ?: image
    }

    private fun validateBeforeDraw(image: ImageBitmap): Boolean {
        if (!OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable &&
            !OhosImageLoadConfig.useSkiaEncodedNoCopy
        ) {
            return true
        }
        if (image is OhosSessionBoundImageBitmap) {
            if (image.isBindingValid()) return true
            OhosSessionBoundImageReloadScheduler.schedule(image)
            return false
        }
        val binding = image.gpuSessionBinding() ?: return true
        // A force-closed backing (hide teardown) has _ptr=0; drawing it SIGSEGVs in Skia.
        if (isBindingValid(binding) && image.asSkiaImageOrNull()?.isClosed != true) return true
        scheduleStaleRecovery(binding)
        return false
    }

    private fun isBindingValid(binding: GpuImageBitmapSessionBinding): Boolean {
        val controllerId = binding.controllerId ?: return true
        return OhosSkiaDirectContextRegistry.isSessionBindingValidForDraw(
            controllerId,
            binding.generation,
        )
    }

    private fun scheduleStaleRecovery(binding: GpuImageBitmapSessionBinding) {
        val controllerId = binding.controllerId ?: return
        synchronized(lock) {
            if (!staleRecoveryScheduledControllerIds.add(controllerId)) return
        }
        val currentGen = OhosSkiaDirectContextRegistry.peekSession(controllerId)?.currentGeneration() ?: -1
        kLog.d(
            "OhosComposeMemory:",
            "staleNoCopyDraw controllerId=$controllerId bitmapGen=${binding.generation} " +
                "currentGen=$currentGen",
        )
        val controller = BasicArkUIViewController.getController(controllerId)
        if (controller != null && controller.isActive()) {
            SelfRenderBackendHooks.prepareSkiaGenerationCompositionRefresh?.invoke(controllerId)
            controller.invalidate()
        } else {
            OhosSkiaDirectContextRegistry.peekSession(controllerId)?.markPendingCompositionRefresh()
        }
    }
}

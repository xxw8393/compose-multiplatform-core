/*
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

package androidx.compose.ui.platform

import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.scene.ComposeSceneRender
import org.jetbrains.skia.DirectContext

/**
 * GL session port for Skia DMA import: make EGL current and ensure [DirectContext] exists.
 * Implemented by the active Skia [ComposeSceneRender] delegate; resolved via registry for Coil / external callers.
 */
internal interface OhosGlImportSession {
    val directContext: DirectContext
    val controllerId: String
    val generation: Int

    /** Main / GL thread: prepareDraw + create DirectContext if needed. */
    fun ensureReadyForImport(): Boolean

    /**
     * Main / GL thread, drain/purge only: same as [ensureReadyForImport] but tolerates an already
     * released window surface by binding for GPU teardown. Must never gate a frame or an import.
     */
    fun ensureReadyForDrain(): Boolean = ensureReadyForImport()
}

internal class SkiaGlImportSession(
    private val render: ComposeSceneRender,
    private val prepareGl: () -> Boolean,
    override val controllerId: String,
    private val prepareGlForDrain: () -> Boolean = prepareGl,
) : OhosGlImportSession {
    private val registrySession get() = OhosSkiaDirectContextRegistry.sessionFor(controllerId)

    override val directContext: DirectContext
        get() = render.peekDirectContext()
            ?: error("SkiaGlImportSession[$controllerId]: DirectContext not created")

    override val generation: Int
        get() = registrySession.currentGeneration()

    override fun ensureReadyForImport(): Boolean =
        render.ensureGpuSessionReady(prepareGl, directContextOnly = true) != null

    override fun ensureReadyForDrain(): Boolean =
        render.ensureGpuSessionReady(
            prepareGlForDrain,
            directContextOnly = true,
            allowTeardownBind = true,
        ) != null
}

internal fun InternalArkUIViewController.prepareGlForDmaImport(): Boolean =
    (this as? BasicArkUIViewController)?.prepareGlForSkiaImport() == true

/** Drain/purge variant: tolerates a released window surface (see [ensureReadyForDrain]). */
internal fun InternalArkUIViewController.prepareGlForDmaDrain(): Boolean =
    (this as? BasicArkUIViewController)?.prepareGlForSkiaImport(allowTeardownBind = true) == true

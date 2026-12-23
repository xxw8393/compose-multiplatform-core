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

/**
 * Optional self-render backend hooks wired from [ohosMain/skia] when that source set is compiled in.
 * Fusion-only builds leave these null so shared OHOS code never references Skia-only symbols.
 */
internal object SelfRenderBackendHooks {
    var prepareFrameSession: ((controllerId: String, isEglReady: () -> Boolean) -> Int?)? = null
    var releaseHideCleanup: ((controllerId: String, releaseEgl: (() -> Boolean)?) -> Unit)? = null
    var disposeControllerSession: ((controllerId: String) -> Unit)? = null
    var isEglReadyForBackgroundPulse: ((controllerId: String) -> Boolean)? = null
    /** True when EGL is ready and a live [org.jetbrains.skia.DirectContext] exists for compose draw. */
    var isSkiaDirectContextReadyForComposition: ((controllerId: String) -> Boolean)? = null
    var syncSkiaSessionEglReadyFromNative: ((controllerId: String, isEglReady: () -> Boolean) -> Unit)? = null
    var installOffscreenLayerCacheIfNeeded: ((offscreenCacheEnabled: Boolean, offscreenSnapshotBudgetBytes: Long) -> Unit)? =
        null
    var releaseOffscreenGlobalCacheIfInstalled: (() -> Unit)? = null
    var registerLowMemoryCallbacks: (() -> Unit)? = null
    /** Fired when [SkiaDirectContextSession] generation bumps (DirectContext dispose/create, EGL inactive). */
    var onDirectContextGenerationChanged: ((controllerId: String, prevGeneration: Int, newGeneration: Int) -> Unit)? =
        null
    /**
     * Clears GPU/text caches after [DirectContext] is ready. Called from [onFrameInner] after
     * [prepareDraw] and before [onDraw] so layout is rebuilt in the same frame.
     */
    var prepareSkiaGenerationCompositionRefresh: ((controllerId: String) -> Unit)? = null
    /**
     * Returns true when [prepareSkiaGenerationCompositionRefresh] ran (caller continues to [onDraw]).
     */
    var runPreDrawSkiaGenerationRefreshIfNeeded: (
        (controllerId: String, prevGeneration: Int?, isActive: Boolean) -> Boolean
    )? = null
    /** Drop Skia surface/DirectContext after another instance released shared EGL. */
    var resetSkiaGpuSessionForPeerTeardown: ((controllerId: String) -> Unit)? = null
    /**
     * True when this controller's EGL context is current on the calling thread.
     * Used to refuse [org.jetbrains.skia.DirectContext.makeGL] when eglReady is stale
     * (unbind / skipped prepareDraw) — otherwise glGetString null → strlen SIGSEGV.
     */
    var isEglCurrentOnCallingThread: ((controllerId: String) -> Boolean)? = null
    /** Recreate DirectContext before pre-draw refresh when peer teardown left session pending. */
    var ensureSkiaDirectContextBeforeRefresh: ((controllerId: String) -> Unit)? = null
    /**
     * Skia OHOS: drain Skia native DMA surface-buffer release queue. Not per-frame — see
     * [androidx.compose.ui.scene.ComposeSceneRender] flush comment for call sites.
     */
    var drainNativeDmaSurfaceBufferReleases: (() -> Unit)? = null
}

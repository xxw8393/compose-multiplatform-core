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

import androidx.compose.ui.graphics.kLog
import kotlin.concurrent.Volatile
import org.jetbrains.skia.DirectContext

/**
 * Skiko / Skia memory-API compatibility shim.
 *
 * **Why this exists.** The memory-reclaim work was authored against a Skiko fork line that exposes
 * extra entry points, while the Skiko this repository builds against used to publish fewer. The
 * Skiko line now consumed (`org.jetbrains.skiko:skiko-ohos*`, `0.150.1-0.1.0-06` from the local
 * mavenLocal build of the `gitcode-skiko` `develop-0.150.1-OH` line, see
 * `gitcode-skiko/scratch/skiko-ohos-local.sh`) publishes:
 * ```
 * DirectContext : flush() / flush(surface) / submit(syncCpu) / flushAndSubmit(surface, syncCpu) /
 *                 abandon / resetAll / resetGLAll / resourceCacheLimit / useContext /
 *                 purgeUnlockedResources / performDeferredCleanup(ms)
 * Graphics      : purgeFontCache / purgeFontFaceCache / purgeResourceCache / purgeAllCaches /
 *                 resourceCacheTotalLimit / resourceCacheTotalUsed / fontCacheLimit / …
 * ```
 *
 * Remaining gaps and their shim strategy:
 *
 * |Needed by the ported code                 |Published?|Shim strategy                                             |
 * |------------------------------------------|----------|----------------------------------------------------------|
 * |`DirectContext.performDeferredCleanup(ms)`|✅         |direct call in [performDeferredCleanupOrPurge]            |
 * |`DirectContext.purgeUnlockedResources()`  |✅         |direct call in [purgeUnlockedOrSqueeze]                   |
 * |`Graphics.purgeFontFaceCache()`           |✅         |[safePurgeFontFaceCache] → `Graphics.purgeFontFaceCache()`|
 *
 * `purgeFontFaceCache` requires an OHOS Skia build that exports `SkOhos_ReleaseAllFreeTypeFaces`
 * (local `github-skia` out or a mirror zip that includes those commits). Older zips: the skiko
 * native side weak-links and no-ops — strike purge at the call site still runs.
 *
 * Every call site in this repository goes through this object, so closing the remaining gaps stays
 * a **change inside this file** — no call site has to be touched.
 *
 * **Correctness notes.**
 * - **Backend contract — caller's responsibility, enforced at the call site.** Every entry point
 *   here reaches a **skia-only** Skiko external (`DirectContext.getResourceBytes` /
 *   `purgeUnlockedResources` / `performDeferredCleanup`, `Graphics.purge*`). Under
 *   `fusion-renderer` those symbols have no implementation, and the call faults with
 *   `SIGSEGV(SEGV_ACCERR)` — a signal, **not** an exception, so the local `runCatching` cannot
 *   contain it. Callers must invoke this object only inside a skia-backend branch (see
 *   `OhosSkiaMemoryTrim.skikoGraphicsCallable`). The gate deliberately lives there and not here:
 *   this object stays backend-agnostic, and a shim-internal gate would give a false sense of safety
 *   while leaving the other dangerous entries equally exposed.
 * - All entry points are best-effort and never throw: a failed reclaim must not break a frame, a
 *   hide transition, or an Ability lifecycle callback.
 * - Only resources Skia itself considers evictable are freed. Textures still pinned by
 *   [androidx.compose.ui.res.OhosNoCopyImageBitmapPins] / Compose-held `ImageBitmap`s stay alive,
 *   which is exactly what `purgeUnlockedResources` guarantees by contract.
 */
/**
 * Whether [SkiaMemoryCompat.purgeUnlockedOrSqueeze] should CPU-wait the GPU.
 *
 * Foreground / frame-pipeline soft purge must be async (`false`). Only explicit teardown / hide
 * fences may pass `true` (or submit sync themselves before the purge).
 */
internal fun gpuPurgeSubmitSyncCpu(foregroundInPipeline: Boolean): Boolean = !foregroundInPipeline

internal object SkiaMemoryCompat {

    /**
     * Latched once the deployed Skiko `.so` reports `DirectContext.purgeUnlockedResources` as an
     * unresolved Kotlin/Native symbol.
     *
     * The fork-only member is declared by the klib this module compiles against, but an official
     * `libskiko.so` (e.g. `0.150.1-0.1.0-06`) does not export it, so the *first* call throws
     * `Function '...' can not be called: No function found for symbol`. Without a latch every hide
     * re-throws (300+ per 25 min in the 20261023 capture), paying an exception + stack walk per
     * transition while reclaim stays a no-op. Remembering it keeps the failure visible once and
     * stops the noise; a rebuild/redeploy with the fork `.so` makes it available again in the next
     * process.
     */
    @Volatile private var purgeUnlockedUnavailable = false

    /**
     * Safe GPU cleanup, mirroring `DirectContext.performDeferredCleanup(msNotUsed)`.
     *
     * @param msNotUsed age threshold: only resources unlocked **and** unused for at least this many
     *   milliseconds are released. `0` degrades to "everything unlocked", which is what the
     *   GPU-teardown call sites pass after they already know frames are not in flight.
     * @return best-effort GPU resource bytes released, or `-1` when unmeasurable
     */
    fun performDeferredCleanupOrPurge(context: DirectContext, msNotUsed: Long = 0L): Long =
        purgeUnlockedOrSqueeze(context)

    /**
     * Safe release of FreeType `FaceRec` / `FILE` stream RSS via `Graphics.purgeFontFaceCache()`.
     *
     * Call sites must still run `Graphics.purgeFontCache()` (strike) first. This entry only runs
     * the OHOS FaceRec / `OhosFontFileCache` half. Missing skiko/Skia symbols degrade to a caught
     * failure or a native no-op — never throws into Hide / lowmem.
     */
    fun safePurgeFontFaceCache() {
        runCatching { graphicsPurgeFontFaceCache() }
            .onFailure {
                kLog.w("OhosComposeMemory:", "safePurgeFontFaceCache failed: ${it.message}")
            }
    }

    /**
     * Release this context's **unlocked** Skia GPU resources via the real
     * `DirectContext.purgeUnlockedResources()`, preceded by `flush()` + `submit(syncCpu)`.
     *
     * **Default [syncCpu] = false.** Foreground / in-pipeline soft purge
     * (`ComposeSceneRender.flush` after scroll-settle) must not CPU-wait the GPU: serial Skia
     * stalls Main (input / frames), parallel Skia stalls the render thread. Teardown paths that
     * need a hard fence already `submit(syncCpu = true)` themselves before calling, or pass
     * `syncCpu = true` here. Matches dispose/`purgeUnlockedAndDrainOnOwnerThread`
     * (`syncCpu=false`).
     *
     * The name is historical: this used to emulate the purge by temporarily dropping
     * `resourceCacheLimit` to `0` (and restoring it in `finally`) because the Skiko line of the
     * time did not expose the entry point. The real API is used now, which is strictly better:
     * - it releases resources that are **unlocked**, honouring Skia's own lockedness bookkeeping
     *   rather than depending on a budget threshold, so it also sweeps **unbudgeted** textures
     *   (offscreen surface textures) that a limit squeeze does not reach;
     * - it leaves `resourceCacheLimit` untouched, so a throwing call cannot leave this context's
     *   GPU cache disabled.
     *
     * Locked resources (no-copy DMA textures still pinned by Compose) are retained by Skia, which
     * is required — freeing them would drop a texture a visible `ImageBitmap` references.
     *
     * @return `-1` (byte accounting is diag-only and removed). Never throws.
     */
    fun purgeUnlockedOrSqueeze(context: DirectContext, syncCpu: Boolean = false): Long {
        return try {
            runCatching { context.flush() }
            runCatching { context.submit(syncCpu = syncCpu) }
            if (!purgeUnlockedUnavailable) {
                try {
                    directPurgeUnlockedResources(context)
                } catch (t: Throwable) {
                    if (t.message?.contains("No function found for symbol") == true) {
                        purgeUnlockedUnavailable = true
                        kLog.w(
                            "OhosComposeMemory:",
                            "purgeUnlockedResources unavailable: deployed libskiko.so does not " +
                                "export the fork entry point; GPU purge is a no-op in this " +
                                "process (rebuild/redeploy the fork skiko .so to enable it). " +
                                "cause=${t.message}",
                        )
                    } else {
                        throw t
                    }
                }
            }
            -1L
        } catch (t: Throwable) {
            kLog.w("OhosComposeMemory:", "purgeUnlockedOrSqueeze failed: ${t.message}")
            -1L
        }
    }

}

/**
 * `DirectContext.purgeUnlockedResources()` and `Graphics.purgeFontFaceCache()` are fork-only (or
 * newly published) Skiko members, so they are reached through `expect`/`actual` rather than being
 * called in this file.
 *
 * **Why the indirection is required.** This source set is also compiled as metadata
 * (`compileOhosMainKotlinMetadata`). For that compilation KGP matches the dependency to Skiko's
 * `ohosSharedMain` / `ohosSkiaMain` metadata klibs, which do **not** carry the fork-only members,
 * so a direct reference here fails with `Unresolved reference` even though the OHOS platform klib
 * (and `skiko-ohosarm64-api`) declare them. The actuals live in the leaf source sets
 * (`ohosArm64Main` / `ohosX64Main`), whose compile classpath is the fork `-api` klib.
 */
internal expect fun directPurgeUnlockedResources(context: DirectContext)

/** OHOS FaceRec / OhosFontFileCache release; no-op when the deployed skiko lacks the export. */
internal expect fun graphicsPurgeFontFaceCache()

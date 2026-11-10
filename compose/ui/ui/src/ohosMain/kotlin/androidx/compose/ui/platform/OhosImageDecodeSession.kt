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

import androidx.compose.ui.internal.identityHashCode
import org.jetbrains.skia.DirectContext

/**
 * Resolved L2 cache identity for [androidx.compose.ui.res.loadImageBitmap]
 * and [androidx.compose.ui.graphics.SkiaNativeImageDecoder].
 *
 * When [controllerId] is omitted, [directContext] is matched against
 * [OhosSkiaDirectContextRegistry] so Coil / external callers sharing the same GL context
 * still get stable `@ctrl` keys and generation.
 */
internal data class OhosImageDecodeSessionKey(
    /** Bare [controllerId], `@ctx{identityHash}@` for unknown contexts, or null. */
    val cacheOwnerKey: String?,
    val generation: Int,
)

internal fun resolveOhosImageDecodeSessionKey(
    controllerId: String?,
    directContext: DirectContext?,
): OhosImageDecodeSessionKey {
    val resolvedControllerId = directContext?.let {
        OhosSkiaDirectContextRegistry.resolveGlSessionControllerId(it, controllerId)
    } ?: controllerId
    if (resolvedControllerId != null) {
        val session = OhosSkiaDirectContextRegistry.sessionFor(resolvedControllerId)
        return OhosImageDecodeSessionKey(
            cacheOwnerKey = resolvedControllerId,
            generation = session.currentGeneration(),
        )
    }
    if (directContext != null) {
        val identity = identityHashCode(directContext)
        return OhosImageDecodeSessionKey(
            cacheOwnerKey = "@ctx$identity@",
            generation = 0,
        )
    }
    return OhosImageDecodeSessionKey(
        cacheOwnerKey = null,
        generation = 0,
    )
}

/**
 * Whether L2 may return a session-bound NoCopy bitmap for [decodeSession].
 * Rejects hits when EGL is inactive, generation drifted, or [directContext] no longer matches registry.
 */
internal fun isOhosImageDecodeSessionCacheable(
    decodeSession: OhosImageDecodeSessionKey,
    directContext: DirectContext?,
): Boolean {
    val ownerKey = decodeSession.cacheOwnerKey ?: return directContext != null
    if (ownerKey.startsWith("@ctx")) {
        return directContext != null
    }
    val sessionControllerId = directContext?.let {
        OhosSkiaDirectContextRegistry.resolveGlSessionControllerId(it, ownerKey)
    } ?: ownerKey
    val session = OhosSkiaDirectContextRegistry.peekSession(sessionControllerId) ?: return false
    if (!session.isEglReady || !session.isDirectContextValid) return false
    if (session.currentGeneration() != decodeSession.generation) return false
    // Parallel: Main CompositionLocal DC is null; session still owns render-thread DC + glOwner.
    // Allow L2 when the session is EGL-ready/valid so DMA no-copy bitmaps can be cached.
    if (directContext == null) {
        return session.renderDirectContext != null ||
            session.glOwnerDispatcher != null ||
            session.directContextState.value != null
    }
    val registryContext = session.directContextState.value
    if (directContext != null && registryContext != null && registryContext !== directContext) {
        return false
    }
    return true
}

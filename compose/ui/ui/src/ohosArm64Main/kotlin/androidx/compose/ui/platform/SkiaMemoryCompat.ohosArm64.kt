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

import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Graphics

// Leaf actuals for Skiko entry points declared in `ohosMain/.../SkiaMemoryCompat.kt`.
// In official Skiko `0.150.1-0.1.0-06`, fork-only entry points are not published on DirectContext.
// Use soft no-op if unavailable so callers degrade safely without crashing or breaking compilation.

internal actual fun directPurgeUnlockedResources(context: DirectContext) {
    context.purgeUnlockedResources()
}

/**
 * Best-effort GPU resource bytes for [context].
 * Official Skiko `0.150.1-0.1.0-06` does not publish `DirectContext.getResourceBytes()`.
 * Return null explicitly so callers know per-context bytes are unmeasurable and ignore probe thresholds.
 * `SkiaMemoryCompat.resourceBytesOrNull` then WARNs once per process and logs `unavailable`, so a
 * blind probe can never be mistaken for a valid measurement (e.g. `before=null` in hilog).
 */
internal actual fun directResourceBytesOrNull(context: DirectContext): Long? = null

/**
 * Soft no-op: official Skiko releases do not publish `Graphics.purgeFontFaceCache()`.
 * Degrades gracefully without compilation errors when building against public Skiko.
 */
internal actual fun graphicsPurgeFontFaceCache() {}

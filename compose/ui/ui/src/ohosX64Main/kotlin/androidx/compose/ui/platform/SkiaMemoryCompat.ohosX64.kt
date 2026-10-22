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

import org.jetbrains.skia.DirectContext

// Leaf actuals for the fork-only Skiko entry points declared in
// `ohosMain/.../SkiaMemoryCompat.kt`. This source set is compiled for the OHOS platform klib only
// (its classpath is the fork `skiko-ohosx64-api` klib), so the direct calls resolve here while
// they would not in the shared `ohosMain` metadata compilation.

internal actual fun directPurgeDeferredCleanup(context: DirectContext, msNotUsed: Long) {
    context.performDeferredCleanup(msNotUsed)
}

internal actual fun directPurgeUnlockedResources(context: DirectContext) {
    context.purgeUnlockedResources()
}

/**
 * Best-effort GPU resource bytes for [context].
 * Official Skiko `0.150.1-0.1.0-06` does not publish `DirectContext.getResourceBytes()`.
 * Return null explicitly so callers know per-context bytes are unmeasurable and ignore probe thresholds.
 */
internal actual fun directResourceBytesOrNull(context: DirectContext): Long? = null

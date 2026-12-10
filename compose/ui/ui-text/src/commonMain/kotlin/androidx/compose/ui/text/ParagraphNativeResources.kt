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

package androidx.compose.ui.text

import androidx.annotation.RestrictTo

/**
 * Eagerly dispose platform-native paragraph resources on the caller thread.
 *
 * On Skia/OHOS this closes the underlying SkParagraph so destruction does not run on the K/N
 * Main GC finalizer thread (observed SIGSEGV in `SkString::~SkString`). No-op on Android.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
expect fun Paragraph.releaseNativeResources()

/**
 * Eagerly dispose all platform-native paragraph resources owned by this [MultiParagraph].
 *
 * Prefer [MultiParagraph.retainNativeResources] / [MultiParagraph.releaseRetainedNativeResources]
 * when the instance may be shared between a layout node and a process-wide paragraph cache.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
expect fun MultiParagraph.releaseNativeResources()

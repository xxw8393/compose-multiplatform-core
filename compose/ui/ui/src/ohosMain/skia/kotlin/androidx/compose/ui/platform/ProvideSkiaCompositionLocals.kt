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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeArkUIViewContainer
import org.jetbrains.skia.OhosImageInteropSession
import org.jetbrains.skiko.ExperimentalSkikoApi

/**
 * Skia composition locals for an OHOS Compose controller.
 *
 * **FontCache / Resolver:** one private cache per controller (container field). Epoch / weight /
 * locale clear layout caches — they must **not** call createFontFamilyResolver again (M×C ladder).
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalSkikoApi::class)
@Composable
internal fun ProvideSkiaCompositionLocals(
    container: ComposeArkUIViewContainer,
    content: @Composable () -> Unit,
) {
    val skiaSession =
        remember(container.id) { OhosSkiaDirectContextRegistry.sessionFor(container.id) }
    val skiaDirectContext by skiaSession.directContextState
    val skiaDirectContextGeneration by skiaSession.generationState
    val imageDecodeContext =
        remember(container.id, skiaDirectContext, skiaDirectContextGeneration) {
            if (skiaDirectContext == null) {
                null
            } else {
                OhosImageDecodeContext(container.id, skiaDirectContextGeneration)
            }
        }
    val imageInteropSession =
        remember(imageDecodeContext) {
            imageDecodeContext?.let(::SkiaOhosImageInteropSession)
                ?: OhosImageInteropSession.Unsupported
        }
    // Subscribe to container's mutableState resolver (normally never replaced after init).
    val fontFamilyResolver = container.fontFamilyResolver
    // Arm only — do not schedule here. Glyph prewarm runs when FontCache is first materialized
    // (first text resolve); text-free controllers never pay FontCollection / preloadGlyphs.
    OhosFontGlyphPrewarm.arm(fontFamilyResolver)

    LaunchedEffect(container.id) {
        composeMemoryReclaimLog {
            "FONT_DIAG resolver once controller=${container.id} " +
                "resolver=${fontFamilyResolver.hashCode()}"
        }
    }

    CompositionLocalProvider(
        LocalOhosSkiaDirectContext provides skiaDirectContext,
        LocalOhosSkiaDirectContextGeneration provides skiaDirectContextGeneration,
        LocalOhosImageDecodeContext provides imageDecodeContext,
        LocalOhosImageInteropSession provides imageInteropSession,
        LocalFontFamilyResolver provides fontFamilyResolver,
    ) {
        content()
    }
}

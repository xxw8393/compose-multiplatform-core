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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.OhosAppLocaleHolder
import androidx.compose.ui.window.ComposeArkUIViewContainer
import org.jetbrains.skia.OhosImageInteropSession
import org.jetbrains.skiko.ExperimentalSkikoApi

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
    val textLayoutRefreshEpoch by skiaSession.textLayoutRefreshEpochState
    val fontWeightScale by container.fontWeightScaleState
    val locale by OhosAppLocaleHolder.localeState
    // Recreate the resolver on a *recreated* DirectContext, a text-cache refresh, font config or
    // locale change so Text remeasures without key() { content() } (which would reset navigation
    // remember state). Never key it on `skiaDirectContextGeneration`: that counter is image-cache
    // bookkeeping (L2/`@gen` invalidation on hide/route/scroll-settle bumps it while the
    // DirectContext stays alive), and `createFontFamilyResolver()` builds a fresh
    // FontCache/FontCollection — so a bare `@gen` bump would drop every resolved typeface and
    // leave on-screen text glyph-less/smeared until the page is re-entered. Font-weight scale
    // still recreates the resolver, so the wght fix does not depend on the image generation.
    val skiaGenerationFontFamilyResolver = remember(
        skiaDirectContext,
        textLayoutRefreshEpoch,
        fontWeightScale,
        locale,
    ) {
        createFontFamilyResolver().also {
            androidx.compose.ui.graphics.kLog.d(
                "FONT_DIAG resolver controller=${container.id} resolver=${it.hashCode()} " +
                    "generation=$skiaDirectContextGeneration epoch=$textLayoutRefreshEpoch " +
                    "scale=$fontWeightScale locale=$locale"
            )
        }
    }

    CompositionLocalProvider(
        LocalOhosSkiaDirectContext provides skiaDirectContext,
        LocalOhosSkiaDirectContextGeneration provides skiaDirectContextGeneration,
        LocalOhosImageDecodeContext provides imageDecodeContext,
        LocalOhosImageInteropSession provides imageInteropSession,
        LocalFontFamilyResolver provides skiaGenerationFontFamilyResolver,
    ) {
        content()
    }
}

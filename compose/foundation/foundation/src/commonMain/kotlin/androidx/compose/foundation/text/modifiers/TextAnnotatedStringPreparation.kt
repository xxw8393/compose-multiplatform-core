/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.foundation.text.modifiers

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.MultiParagraphIntrinsics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.SystemFontFamily
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

internal expect val isOhosBtmPlatform: Boolean
internal val btmEnabled: Boolean
    get() =
        isOhosBtmPlatform &&
            ComposeFoundationFlags.isBtmTextPreparationEnabled &&
            ComposeFoundationFlags.isTextLayoutOffloadInPrefetchEnabled

@Composable
internal fun PrepareTextAnnotatedStringDuringComposition(
    text: AnnotatedString,
    style: TextStyle,
    resolver: FontFamily.Resolver,
    softWrap: Boolean,
) {
    val owner = currentBtmOwner ?: return
    if (text.text.isEmpty()) return
    val key =
        buildTextAnnotatedStringPreparationKey(
            text,
            style,
            LocalDensity.current,
            LocalLayoutDirection.current,
            resolver,
            softWrap,
        )
    remember(owner, key) {
        TextPreparationCoordinator.requests.registerTextAnnotatedString(owner, key)
    }
}

/** Canonical input shared by composition-time registration and foreground lookup. */
internal fun buildTextAnnotatedStringPreparationKey(
    text: AnnotatedString,
    style: TextStyle,
    density: Density,
    layoutDirection: LayoutDirection,
    fontFamilyResolver: FontFamily.Resolver,
    softWrap: Boolean,
): TextAnnotatedStringPrefetchKey =
    TextAnnotatedStringPrefetchKey(
        annotatedString = text,
        resolvedStyle = resolveDefaults(style, layoutDirection),
        densityValue = density.density,
        fontScaleValue = density.fontScale,
        layoutDirection = layoutDirection,
        fontFamilyResolver = fontFamilyResolver,
        softWrap = softWrap,
    )

internal fun scheduleTextAnnotatedStringPreparation(
    owner: OwnerToken,
    key: TextAnnotatedStringPrefetchKey,
    source: String,
): Boolean {
    if (!isTextAnnotatedStringPreparationSupported(key)) return false
    return TextPreparationCoordinator.scheduleTextAnnotatedStringIfAbsent(owner, key, source) {
        MultiParagraphIntrinsics(
                annotatedString = key.annotatedString,
                style = key.resolvedStyle,
                density = Density(key.densityValue, key.fontScaleValue),
                fontFamilyResolver = key.fontFamilyResolver,
                placeholders = emptyList(),
                softWrap = key.softWrap,
            )
            .also { it.maxIntrinsicWidth }
    }
}

internal fun isTextAnnotatedStringPreparationSupported(
    key: TextAnnotatedStringPrefetchKey
): Boolean {
    // Filter unsupported input before entering the admission retry registry.
    fun isSystemFont(family: FontFamily?) = family == null || family is SystemFontFamily
    return isSystemFont(key.resolvedStyle.fontFamily) &&
        key.annotatedString.spanStyles.all { isSystemFont(it.item.fontFamily) }
}

internal data class TextAnnotatedStringPrefetchKey(
    val softWrap: Boolean,
    val annotatedString: AnnotatedString,
    val resolvedStyle: TextStyle,
    val densityValue: Float,
    val fontScaleValue: Float,
    val layoutDirection: LayoutDirection,
    val fontFamilyResolver: FontFamily.Resolver,
) {
    val textHash: Long = annotatedString.text.hashCode().toLong()

    override fun hashCode(): Int = annotatedString.hashCode() * 31 + resolvedStyle.hashCode()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TextAnnotatedStringPrefetchKey) return false
        // Full AnnotatedString comparison (text + all annotations + paragraph styles)
        if (softWrap != other.softWrap) return false
        if (annotatedString != other.annotatedString) return false
        if (resolvedStyle != other.resolvedStyle) return false
        if (densityValue != other.densityValue) return false
        if (fontScaleValue != other.fontScaleValue) return false
        if (layoutDirection != other.layoutDirection) return false
        // Resolver instance identity: same resolver object, not just same hash
        if (fontFamilyResolver !== other.fontFamilyResolver) return false
        return true
    }
}

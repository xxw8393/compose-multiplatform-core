/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.SystemFontFamily
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

@Composable
@NonRestartableComposable
internal fun PreparePlainTextDuringComposition(
    text: String,
    style: TextStyle,
    resolver: FontFamily.Resolver,
    overflow: TextOverflow,
    softWrap: Boolean,
    maxLines: Int,
    minLines: Int,
) {
    if (!btmEnabled || text.isEmpty()) return
    // Match rich BTM's font safety boundary; dynamic/custom fonts stay synchronous.
    val family = style.fontFamily
    if (family != null && family !is SystemFontFamily) return
    val session = currentRichTextPreparationSession ?: return
    if (!session.isActive) return
    val density = LocalDensity.current
    val snapshotDensity = Density(density.density, density.fontScale)
    val direction = LocalLayoutDirection.current
    // A Lazy item's outer constraints are NOT the Text child's final constraints.
    // Natural-width layout also covers horizontal-scroll code lines. Foreground
    // validates real width/height; a mismatch still reuses the prepared intrinsics.
    val constraints = Constraints()
    val key =
        btmPlainKey(
            text,
            style,
            snapshotDensity,
            direction,
            resolver,
            overflow,
            softWrap,
            maxLines,
            minLines,
        )
    remember(session, key) {
        session.submitBtmPlain(key) {
            createPrefetchedParagraphLayout(
                key.layout,
                text,
                key.resolvedStyle,
                snapshotDensity,
                direction,
                resolver,
                overflow,
                softWrap,
                maxLines,
                minLines,
                constraints,
                btmPreparation = true,
            )
        }
    }
}

/** Exact effective width; a bounded height must not truncate a prebuilt layout differently. */
internal fun canReuseBtmParagraph(width: Int, height: Int, target: Constraints): Boolean =
    width == target.maxWidth && height <= target.maxHeight

internal class BtmPlainKey(
    val layout: TextPrefetchKey,
    val resolvedStyle: TextStyle,
    val resolver: FontFamily.Resolver,
) {
    val text
        get() = layout.text

    override fun hashCode(): Int = layout.hashCode()

    override fun equals(other: Any?): Boolean =
        other is BtmPlainKey &&
            layout == other.layout &&
            resolver === other.resolver &&
            resolvedStyle == other.resolvedStyle
}

internal fun btmPlainKey(
    text: String,
    style: TextStyle,
    density: Density,
    direction: LayoutDirection,
    resolver: FontFamily.Resolver,
    overflow: TextOverflow,
    softWrap: Boolean,
    maxLines: Int,
    minLines: Int,
): BtmPlainKey =
    BtmPlainKey(
        TextPrefetchSupport.buildTextPrefetchKey(
            text,
            style,
            density,
            direction,
            resolver,
            overflow,
            softWrap,
            maxLines,
            minLines,
            Constraints(),
        ),
        resolveDefaults(style, direction),
        resolver,
    )

@Composable
internal fun PrepareBtmRichText(
    text: AnnotatedString,
    style: TextStyle,
    resolver: FontFamily.Resolver,
    softWrap: Boolean,
) {
    val session = currentRichTextPreparationSession ?: return
    if (!session.isActive || text.text.isEmpty()) return
    val key =
        buildRichTextPreparationKey(
            text,
            style,
            LocalDensity.current,
            LocalLayoutDirection.current,
            resolver,
            softWrap,
        )
    remember(session, key) { session.submitBtmRich(key) }
}

/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.AppIconProvider
import kotlinx.coroutines.delay

private const val MAX_RETRY_COUNT = 5
private const val RETRY_DELAY_MS = 500L

@Composable
internal actual fun SplitModePlaceholderIcon(modifier: Modifier) {
    var loadedPainter by remember { mutableStateOf<Painter?>(null) }

    LaunchedEffect(Unit) {
        repeat(MAX_RETRY_COUNT + 1) { attempt ->
            loadedPainter = AppIconProvider.getAppIconPainter()
            if (loadedPainter != null || attempt == MAX_RETRY_COUNT) {
                return@LaunchedEffect
            }
            delay(RETRY_DELAY_MS)
        }
    }

    loadedPainter?.let { painter ->
        Image(
            painter = painter,
            contentDescription = "App Icon",
            modifier = modifier,
            alignment = Alignment.Center,
            contentScale = ContentScale.Fit
        )
    }
}

/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(androidx.compose.runtime.InternalComposeApi::class)

package androidx.compose.ui.adaptive.foldcrease

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

import androidx.compose.ui.platform.LocalArkUIViewController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInterfaceOrientation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FoldCreaseManager
import androidx.compose.ui.window.rememberComposeHostDisplayOriginPx

@Composable
internal actual fun rememberFoldDisplayOriginPx(): IntOffset? =
    rememberComposeHostDisplayOriginPx(LocalArkUIViewController.current)

@Composable
internal actual fun rememberFoldDisplaySizePx(): IntSize? =
    FoldCreaseManager.getInstance(LocalArkUIViewController.current).foldDisplaySizePx

@Composable
actual fun rememberFoldCreaseArea(): FoldCreaseArea {
    val viewController = LocalArkUIViewController.current
    val foldCreaseManager = FoldCreaseManager.getInstance(viewController)
    val orientation = LocalInterfaceOrientation.current
    DisposableEffect(orientation) {
        foldCreaseManager.refreshFoldRegion()
        onDispose {}
    }
    val (foldRegionList, foldStatusInt) = foldCreaseManager.getFoldCreaseInfo()
    val isFoldable = foldCreaseManager.isFoldable
    val density = LocalDensity.current

    // Map fold status int to FoldState enum
    val foldState = FoldState.fromValue(foldStatusInt)

    // Convert all crease rectangles from px to dp
    // Supports both single-fold and dual-fold devices
    val creaseRegions = with(density) {
        foldRegionList.map { crease ->
            CreaseRegion(
                left = crease.left.toDp(),
                top = crease.top.toDp(),
                width = crease.width.toDp(),
                height = crease.height.toDp()
            )
        }
    }

    // Return FoldCreaseArea with all crease regions
    return FoldCreaseArea(
        state = foldState,
        creases = creaseRegions,
        isFoldable = isFoldable,
    )
}

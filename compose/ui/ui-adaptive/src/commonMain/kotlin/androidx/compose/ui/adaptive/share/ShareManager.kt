/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.share

import androidx.compose.runtime.Composable

/**
 * Cross-platform system share manager.
 *
 * Provides a unified API for sharing content across HarmonyOS, Android, and iOS.
 * Obtain an instance via [rememberShareManager] in a Composable context.
 */
expect class ShareManager {
    /**
     * Share a single item.
     *
     * @param item The content to share
     * @param config Share panel configuration (HarmonyOS-specific options are silently ignored on other platforms)
     * @return [ShareResult] indicating completion, cancellation, or failure
     */
    suspend fun share(item: ShareItem, config: ShareConfig = ShareConfig()): ShareResult

    /**
     * Share multiple items (batch share).
     *
     * - HarmonyOS: Native support, max 500 records, total size ≤ 200KB (IPC limit)
     * - Android: Uses ACTION_SEND_MULTIPLE for file URIs; concatenates pure text items
     * - iOS: UIActivityViewController with multiple activity items
     *
     * @param items List of content items to share
     * @param config Share panel configuration
     * @return [ShareResult] indicating completion, cancellation, or failure
     */
    suspend fun shareMultiple(items: List<ShareItem>, config: ShareConfig = ShareConfig()): ShareResult

    /**
     * Check if system share is available on the current platform.
     */
    fun isShareAvailable(): Boolean
}

/**
 * Obtain a [ShareManager] instance in a Composable context.
 *
 * Internally handles platform context acquisition — developers need not worry about platform differences.
 * - HarmonyOS: Obtains messenger via [LocalArkUIViewController]
 * - Android: Obtains Context via [LocalContext.current]
 * - iOS: No context needed
 */
@Composable
expect fun rememberShareManager(): ShareManager

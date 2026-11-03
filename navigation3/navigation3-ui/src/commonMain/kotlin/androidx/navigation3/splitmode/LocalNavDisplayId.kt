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

package androidx.navigation3.splitmode

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Internal CompositionLocal carrying a [androidx.navigation3.ui.NavDisplay] instance's
 * identity from its `navDisplayId` parameter to the split mode hook.
 *
 * Provided by [androidx.navigation3.ui.NavDisplay] itself (from the `navDisplayId` param)
 * and read by [androidx.navigation3.splitmode.NavDisplaySplitModeHook] to match against
 * [SplitModeConfig.homeNavigationId]. When `homeNavigationId` is non-null, only the
 * NavDisplay whose id matches activates split mode; others are suppressed to single-pane.
 *
 * This is module-internal plumbing — callers set the id via the `navDisplayId` parameter
 * on [androidx.navigation3.ui.NavDisplay], not via this CompositionLocal directly.
 */
internal val LocalNavDisplayId: ProvidableCompositionLocal<String?> =
    staticCompositionLocalOf { null }

/*
 * Copyright 2025 The Android Open Source Project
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

package androidx.navigation3.scene

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import androidx.navigation3.fastAnyOrAny
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator

/**
 * A [NavEntryDecorator] that sets a [LocalLifecycleOwner] for each entry that sets the maximum
 * [Lifecycle.State] of that entry to [Lifecycle.State.CREATED] once that entry leaves the
 * [entries]. Entries that are on the back stack are unchanged (they can go to
 * [Lifecycle.State.RESUMED]).
 *
 * @param entries the current back stack of [NavEntry] instances.
 */
@Composable
internal fun <T : Any> rememberBackStackAwareLifecycleNavEntryDecorator(
    entries: List<NavEntry<T>>
): NavEntryDecorator<T> {
    val updatedEntries by rememberUpdatedState(entries)
    return NavEntryDecorator { entry ->
        val isInBackStack = updatedEntries.fastAnyOrAny { it.contentKey == entry.contentKey }
        val backStackMaxLifecycle =
            if (isInBackStack) Lifecycle.State.RESUMED else Lifecycle.State.CREATED
        val maxLifecycle =
            minLifecycleState(
                backStackMaxLifecycle,
                LocalNavEntryMaxLifecycleOverrides.current[entry.contentKey],
            )
        val owner = rememberLifecycleOwner(maxLifecycle = maxLifecycle)
        CompositionLocalProvider(LocalLifecycleOwner provides owner) { entry.Content() }
    }
}


//region ohos
/** Lifecycle caps for scenes that keep a hidden entry composed to retain its state. */
internal val LocalNavEntryMaxLifecycleOverrides:
    ProvidableCompositionLocal<Map<Any, Lifecycle.State>> = compositionLocalOf { emptyMap() }

private fun minLifecycleState(
    first: Lifecycle.State,
    second: Lifecycle.State?,
): Lifecycle.State =
    if (second == null || first.ordinal <= second.ordinal) first else second

//endregion

/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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

package androidx.compose.foundation.lazy.layout

import androidx.collection.mutableObjectLongMapOf
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.collection.mutableVectorOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.interop.OhosTrace
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.platform.ChoreographerManager
import androidx.compose.ui.platform.FrameCallback
import androidx.compose.ui.platform.LocalArkUIViewController
import androidx.compose.ui.unit.Constraints
import kotlinx.coroutines.Runnable

val LocalOpenPrefetch = staticCompositionLocalOf {
    true  // On by default, consistent with behavior before Local was introduced
}
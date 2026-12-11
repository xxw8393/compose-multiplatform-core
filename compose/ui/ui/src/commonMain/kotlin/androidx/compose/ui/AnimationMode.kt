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

package androidx.compose.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.CmpAnimationMode

/**
 * The creation-time animation policy of the current CMP rendering instance.
 *
 * Business adapters may read this to choose an explicit native animation producer. Providing a
 * different local value does not override the owning Scene or GraphicsLayer's execution policy.
 * Hosts without an instance policy report [CmpAnimationMode.Official].
 */
val LocalCmpAnimationMode = staticCompositionLocalOf { CmpAnimationMode.Official }

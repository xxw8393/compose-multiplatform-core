/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.runtime

import androidx.compose.ui.platform.SynchronizedObject
import androidx.compose.ui.platform.makeSynchronizedObject
import androidx.compose.ui.platform.synchronized as uiSynchronized

internal fun platformLockObject(): SynchronizedObject = makeSynchronizedObject()

internal inline fun <R> synchronized(lock: SynchronizedObject, block: () -> R): R =
    uiSynchronized(lock, block)

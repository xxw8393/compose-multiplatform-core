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

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.platform.LowMemoryMonitor
import androidx.compose.ui.platform.OnLowMemoryCallback
import kotlin.native.concurrent.ThreadLocal

internal actual val isOhosBtmPlatform: Boolean
    get() = true

@ThreadLocal
internal actual var currentRichTextPreparationSession: RichTextPreparationSession? = null


// Each UI thread reuses only the native layout objects it created.
@ThreadLocal private var layoutReuseCache: RichTextLayoutReuseCache? = null

@OptIn(InternalComposeApi::class)
internal actual fun richTextLayoutReuseCache(): RichTextLayoutReuseCache? =
    layoutReuseCache ?: RichTextLayoutReuseCache().also { cache ->
        layoutReuseCache = cache
        LowMemoryMonitor.addCallback(OnLowMemoryCallback { _, _ -> cache.clear() })
    }

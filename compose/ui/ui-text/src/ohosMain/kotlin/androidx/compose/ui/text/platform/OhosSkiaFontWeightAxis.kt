/*
 * Copyright 2026 Eazytec Co., Ltd.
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
package androidx.compose.ui.text.platform

import org.jetbrains.skia.FontVariation
import org.jetbrains.skia.Typeface as SkTypeface

/** Applies HarmonyOS VF **wght**; no-op when clone fails (static faces). */
internal fun SkTypeface.withOhosWghtAxis(weight: Int): SkTypeface {
    if (weight !in 1..1000) return this
    return try {
        makeClone(arrayOf(FontVariation("wght", weight.toFloat())))
    } catch (_: Throwable) {
        this
    }
}

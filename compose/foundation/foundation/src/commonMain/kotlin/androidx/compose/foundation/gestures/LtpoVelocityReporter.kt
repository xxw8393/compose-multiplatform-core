/*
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

package androidx.compose.foundation.gestures

import androidx.compose.ui.ExperimentalTencentComposeUiApi
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.reportTranslateVelocity

private const val LTPO_DIAGNOSTICS_ENABLED = false

@OptIn(ExperimentalTencentComposeUiApi::class)
internal fun reportLtpoTranslateVelocity(pxPerSecond: Float, densityScale: Float? = null) {
    if (LTPO_DIAGNOSTICS_ENABLED) {
        kLog.i(
            "CMP_LTPO reportLtpoTranslateVelocity pxPerSecond=$pxPerSecond",
            "densityScale=$densityScale"
        )
    }
    reportTranslateVelocity(pxPerSecond, densityScale)
}

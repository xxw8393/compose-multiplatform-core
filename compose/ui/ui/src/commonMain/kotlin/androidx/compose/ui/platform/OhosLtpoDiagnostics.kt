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

package androidx.compose.ui.platform

internal object OhosLtpoDiagnostics {
    /**
     * Build-time generated from Gradle properties.
     *
     * Master switches: `androidx.kLogLevel` / `androidx.ohosTraceEnabled`.
     * Incremental gate: `androidx.ohosLtpoDiagnostics` (LTPO-only; default false).
     *
     * - LOG_ENABLED   = ohosLtpoDiagnostics && kLogLevel==DEBUG
     * - TRACE_ENABLED = ohosLtpoDiagnostics && ohosTraceEnabled
     */
    const val LOG_ENABLED: Boolean = OhosLtpoDiagnosticsConfig.LOG_ENABLED
    const val TRACE_ENABLED: Boolean = OhosLtpoDiagnosticsConfig.TRACE_ENABLED
}

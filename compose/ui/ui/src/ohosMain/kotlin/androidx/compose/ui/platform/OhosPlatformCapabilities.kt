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

package androidx.compose.ui.platform

/**
 * Unified capability contract for OHOS platform adaptations (#4) so framework and scene code
 * inject behavior explicitly instead of scattering platform conditionals or globals.
 */
internal interface OhosPlatformCapabilities {
    /** Single selected default image decode path (#3). */
    val defaultImageDecodeMode: OhosImageDecodeMode

    /** Whether on-demand VSync suppression is enabled for static/hidden pages (#21). */
    val enableOnDemandVsync: Boolean

    /** Whether pure Compose pages start in single-layer mode without sandwich interop (#31). */
    val enableSingleLayerFastPath: Boolean

    /** Whether accessibility semantics building is gated on system a11y enabled state (#16). */
    val enableLazyAccessibility: Boolean
}

internal enum class OhosImageDecodeMode {
    /** Default unified path: async N-API decode with lifecycle-bound pins. */
    NAPI_ASYNC_WITH_PIN,

    /** Explicit fallback path kept only for compatibility testing. */
    LEGACY_FFRT
}

internal object DefaultOhosPlatformCapabilities : OhosPlatformCapabilities {
    override val defaultImageDecodeMode: OhosImageDecodeMode =
        OhosImageDecodeMode.NAPI_ASYNC_WITH_PIN
    override val enableOnDemandVsync: Boolean = true
    override val enableSingleLayerFastPath: Boolean = true
    override val enableLazyAccessibility: Boolean = true
}

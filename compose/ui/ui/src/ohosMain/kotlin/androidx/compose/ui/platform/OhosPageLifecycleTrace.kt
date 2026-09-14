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

package androidx.compose.ui.platform

import androidx.compose.ui.interop.OhosTrace

/** IR011 SR002 page lifecycle HiTrace helpers. */
internal object OhosPageLifecycleTrace {
    fun aboutToAppear(controllerId: String) {
        OhosTrace.tracePoint("compose:page_lifecycle:about_to_appear")
        OhosTrace.traceValue("compose:page_lifecycle:controller_id", controllerId.hashCode().toLong())
    }

    fun onPageShow(controllerId: String, active: Boolean) {
        OhosTrace.traceSync("compose:page_lifecycle:on_page_show") {
            OhosTrace.traceValue("compose:page_lifecycle:controller_id", controllerId.hashCode().toLong())
            OhosTrace.traceValue("compose:page_lifecycle:active", if (active) 1L else 0L)
        }
    }

    fun onPageHide(controllerId: String, active: Boolean) {
        OhosTrace.tracePoint("compose:page_lifecycle:on_page_hide")
        OhosTrace.traceValue("compose:page_lifecycle:controller_id", controllerId.hashCode().toLong())
        OhosTrace.traceValue("compose:page_lifecycle:active", if (active) 1L else 0L)
    }

    fun onSurfaceShow(controllerId: String) {
        OhosTrace.tracePoint("compose:page_lifecycle:on_surface_show")
        OhosTrace.traceValue("compose:page_lifecycle:controller_id", controllerId.hashCode().toLong())
    }

    fun onSurfaceHide(controllerId: String) {
        OhosTrace.tracePoint("compose:page_lifecycle:on_surface_hide")
        OhosTrace.traceValue("compose:page_lifecycle:controller_id", controllerId.hashCode().toLong())
    }
}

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

/**
 * Per-[controllerId] LTPO reporting contexts for Hybrid routing (§4.6 fallback when sync stack is empty).
 *
 * **Threading:** Main/UI thread only; fallback id from OHOS [installOhosLtpoHybridRouting] via
 * [OhosLtpoSyncReportingScope] enter/exit hooks ([kotlin.native.concurrent.ThreadLocal]).
 */
internal object LtpoControllerRegistry {
    private val contexts = mutableMapOf<String, OhosLtpoReportingContext>()

    fun register(controllerId: String, context: OhosLtpoReportingContext) {
        contexts[controllerId] = context
    }

    fun unregister(controllerId: String) {
        contexts.remove(controllerId)
    }

    internal fun get(controllerId: String): OhosLtpoReportingContext? = contexts[controllerId]
}

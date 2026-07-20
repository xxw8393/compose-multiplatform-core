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

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized

/**
 * Process-local refresh-rate cache sourced from ArkTS window callbacks.
 */
internal object FrameMetricsRefreshRateRegistry {
    private val lock = platformLockObject()
    private var refreshRateHz: Float? = null
    private var refreshRateSource: String? = null
    private var updatedAtEpochMs: Long = 0L

    fun update(hz: Float?, source: String? = null) {
        synchronized(lock) {
            refreshRateHz = hz?.takeIf { it.isFinite() && it > 0f }
            source?.takeIf { it.isNotBlank() }?.let { refreshRateSource = it }
            updatedAtEpochMs = platform.posix.time(null).toLong() * 1000L
        }
    }

    fun current(): Float? = synchronized(lock) { refreshRateHz }

    fun currentSource(): String? = synchronized(lock) { refreshRateSource }

    fun diagnostics(): Map<String, String> = synchronized(lock) {
        buildMap {
            refreshRateHz?.let { put("refreshRateHz", it.toString()) }
            refreshRateSource?.let { put("refreshRateSource", it) }
            if (updatedAtEpochMs > 0) put("refreshRateUpdatedAtEpochMs", updatedAtEpochMs.toString())
        }
    }

    val provider: FrameMetricsRefreshRateProvider = FrameMetricsRefreshRateProvider { current() }
}

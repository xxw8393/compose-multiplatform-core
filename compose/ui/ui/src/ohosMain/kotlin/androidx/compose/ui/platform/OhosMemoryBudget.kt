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

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.graphics.kLog
import kotlin.concurrent.Volatile

/**
 * Process-wide memory pressure gate for OHOS memory-sensitive work (offscreen warmup, lazy prefetch).
 *
 * Driven by host [LowMemoryMonitor.notifyLowMemoryFromHost] / HarmonyOS `onMemoryLevel` — not by
 * polling a free-memory ratio. [reset] on page show clears sticky pressure so a new page can retry
 * unless the system immediately reports pressure again.
 */
@OptIn(InternalComposeApi::class)
object OhosMemoryBudget {
    @Volatile
    private var currentLevel: LowMemoryLevel? = null

    init {
        LowMemoryMonitor.addCallback { level, _ ->
            if (!OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()) return@addCallback
            currentLevel = level
            kLog.i("LowMemory: OhosMemoryBudget pressure level=${level.name}")
        }
    }

    fun currentLevel(): LowMemoryLevel? =
        if (OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()) currentLevel else null

    /** True when reclaim is off or no [LowMemoryLevel] was reported since the last [reset]. */
    fun isHealthy(): Boolean =
        !OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch() || currentLevel == null

    /** Clears sticky pressure (e.g. on page show, before retrying warmup / prefetch). */
    fun reset() {
        if (!OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()) return
        if (currentLevel != null) {
            kLog.d("LowMemory: OhosMemoryBudget reset (was ${currentLevel?.name})")
        }
        currentLevel = null
        OhosLowMemoryDefaults.restoreOffscreenBudget()
    }
}

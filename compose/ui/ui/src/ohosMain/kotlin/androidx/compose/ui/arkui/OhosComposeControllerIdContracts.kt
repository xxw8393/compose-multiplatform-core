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

package androidx.compose.ui.arkui

import kotlinx.atomicfu.atomic

/**
 * Stable contract aligned with ArkTS `` Compose_${index} ``, where index starts at 0.
 *
 * Changing [AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID] or the ArkTS first-id rule
 * requires the same change in:
 * - [androidx.compose.ui.arkui.frame.FrameController], where `isMultiInstance` treats
 *   `Compose_0` as a single instance;
 * - the page-level accessibility initial-focus heuristic in
 *   [androidx.compose.ui.platform.accessibility.SemanticsOwnerListenerImpl];
 * - the comments and constants in `compose/ui/ui-arkui/.../compose/Compose.ets`,
 *   `skiarender/Compose.ets`, and `fusionRenderer/Compose.ets`.
 *
 * When [androidx.compose.ui.window.ComposeArkUIViewControllerConfiguration.id] is unset,
 * [OhosComposeControllerIdAllocator] assigns `` Compose_0 ``, `` Compose_1 ``, and so on.
 * Those ids are unique only among CMP controllers. If the OS maps ids across frameworks,
 * the system or host keeps them globally unique. CMP does not reserve unknown host ranges.
 */
internal object OhosComposeControllerIdContracts {
    /** First automatic id when an ArkTS `GeneratedIndex` counter starts at 0. Must be `Compose_0`. */
    const val AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID: String = "Compose_0"

    /** Automatic id prefix. Matches the ArkTS template `` `Compose_${index}` ``. */
    const val AUTO_GENERATED_CONTROLLER_ID_PREFIX: String = "Compose_"

    /**
     * Accepts only ids the in-process allocator can emit: `` Compose_0 ``, `` Compose_1 ``, ...
     * Leading zeros are invalid, so one number cannot be written more than one way.
     */
    fun isValidControllerId(id: String): Boolean {
        if (!id.startsWith(AUTO_GENERATED_CONTROLLER_ID_PREFIX)) return false
        val suffix = id.substring(AUTO_GENERATED_CONTROLLER_ID_PREFIX.length)
        if (suffix.isEmpty() || suffix.any { it !in '0'..'9' }) return false
        return suffix == "0" || suffix.first() != '0'
    }

    init {
        require(AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID == AUTO_GENERATED_CONTROLLER_ID_PREFIX + "0") {
            "AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID must be prefix + '0' (ArkTS first auto id contract)."
        }
    }
}

/**
 * Assigns a process-unique `` Compose_<n> `` to a CMP controller that does not set
 * [androidx.compose.ui.window.ComposeArkUIViewControllerConfiguration.id].
 * **n** starts at 0 and increases. The id is independent of the host ArkUI namespace.
 */
internal object OhosComposeControllerIdAllocator {
    private val nextSuffix = atomic(0)

    fun allocateAutoControllerId(): String {
        val prefix = OhosComposeControllerIdContracts.AUTO_GENERATED_CONTROLLER_ID_PREFIX
        while (true) {
            val cur = nextSuffix.value
            if (nextSuffix.compareAndSet(cur, cur + 1)) {
                return prefix + cur.toString()
            }
        }
    }
}

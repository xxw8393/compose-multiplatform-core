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
 * 与 ArkTS 侧 `` Compose_${index} ``（index 从 0 递增）对齐的 **稳定契约**。
 *
 * 修改 [AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID] 或 ArkTS 首包 id 规则时，必须同步：
 * - [androidx.compose.ui.arkui.frame.FrameController]（`isMultiInstance` 将 `Compose_0` 视为非多实例）；
 * - [androidx.compose.ui.platform.accessibility.SemanticsOwnerListenerImpl] 内多表面「页面级」无障碍首焦启发式；
 * - `compose/ui/ui-arkui/.../compose/Compose.ets`、`skiarender/Compose.ets`、`fusionRenderer/Compose.ets` 的注释与常量。
 *
 * Kotlin（CMP）侧未显式配置 [androidx.compose.ui.window.ComposeArkUIViewControllerConfiguration.id] 时，由
 * [OhosComposeControllerIdAllocator] 在进程内自增分配 `` Compose_0 ``、`` Compose_1 ``、…，仅保证 **CMP 控制器之间**
 * 不重复。若操作系统对多框架做内部 id 映射，应由系统/宿主保证全局唯一；CMP 作为三方框架 **不** 为未知宿主 id 区间做避让。
 */
internal object OhosComposeControllerIdContracts {
    /** ArkTS 每个 `GeneratedIndex` 计数器从 0 递增时，**第一条**自动 id 必须为 `Compose_0`。 */
    const val AUTO_GENERATED_PRIMARY_SURFACE_CONTROLLER_ID: String = "Compose_0"

    /** 自动 id 前缀；与 ArkTS 模板 `` `Compose_${index}` `` 一致。 */
    const val AUTO_GENERATED_CONTROLLER_ID_PREFIX: String = "Compose_"

    /**
     * 仅接受内部自增分配器可生成的规范格式：`` Compose_0 ``、`` Compose_1 ``、…。
     * 前导零会被视为非法，避免同一个数字出现多种文本形式。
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
 * 为未手写 [androidx.compose.ui.window.ComposeArkUIViewControllerConfiguration.id] 的 CMP 控制器分配进程内唯一的
 * `` Compose_<n> ``（**n** 从 0 单调递增）；与宿主 ArkUI 命名空间无关。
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

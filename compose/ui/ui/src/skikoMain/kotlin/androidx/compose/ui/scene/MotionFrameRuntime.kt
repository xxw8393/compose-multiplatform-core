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

package androidx.compose.ui.scene

import androidx.compose.ui.platform.makeSynchronizedObject
import androidx.compose.ui.platform.synchronized

/**
 * Process-wide motion frame signal updated from [SingleComposeSceneRenderingScope.render].
 *
 * Skiko hosts use [androidx.compose.runtime.BroadcastFrameClock.hasAwaiters]; OHOS installs
 * [platformFrameClockActivityProbe] for frame-clock callbacks driven outside the scene clock.
 * Ordinary platform callbacks must not be reported by the probe because they do not establish
 * continuous motion.
 */
internal object MotionFrameRuntime {
    private val lock = makeSynchronizedObject(null)
    private val sceneMotionStates = HashMap<BaseComposeScene, Boolean>()
    private val controllerToSceneMap = HashMap<String, BaseComposeScene>()

    var isContinuousMotionFrame: Boolean = false
        private set

    internal var platformFrameClockActivityProbe: () -> Boolean = { false }

    fun registerControllerScene(controllerId: String, scene: BaseComposeScene) {
        synchronized(lock) {
            controllerToSceneMap[controllerId] = scene
        }
    }

    fun unregisterControllerScene(controllerId: String) {
        synchronized(lock) {
            val scene = controllerToSceneMap.remove(controllerId) ?: return@synchronized
            if (!controllerToSceneMap.containsValue(scene)) {
                sceneMotionStates.remove(scene)
            }
            isContinuousMotionFrame = sceneMotionStates.values.any { it }
        }
    }

    fun isContinuousMotionFrameForController(controllerId: String): Boolean {
        if (controllerId.isBlank()) return isContinuousMotionFrame
        return synchronized(lock) {
            controllerToSceneMap[controllerId]?.let { sceneMotionStates[it] } ?: isContinuousMotionFrame
        }
    }

    internal fun hasPlatformFrameClockActivity(): Boolean = platformFrameClockActivityProbe()

    internal fun updateContinuousMotion(
        scene: BaseComposeScene,
        broadcastFrameClockHasAwaiters: Boolean,
    ): Boolean {
        val hasAwaiters = broadcastFrameClockHasAwaiters || platformFrameClockActivityProbe()
        synchronized(lock) {
            sceneMotionStates[scene] = hasAwaiters
            isContinuousMotionFrame = sceneMotionStates.values.any { it }
        }
        return hasAwaiters
    }
}

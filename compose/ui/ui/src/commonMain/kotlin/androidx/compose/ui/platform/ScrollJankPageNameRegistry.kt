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

import kotlin.concurrent.Volatile

/**
 * Process-wide snapshot consumed by OHOS scroll-jank HiAppEvent (`pageName` / fallback).
 *
 * - [userPageName] is updated from composition via [TrackOhosScrollJankPageName] or [RememberOhosScrollJankPageName].
 * - [controllerId] is set by the active [androidx.compose.ui.scene.ComposeSceneMediator] (Compose root).
 *
 * Multi-instance: last writer wins; use distinct [userPageName] or controller ids when correlating.
 */
object ScrollJankPageNameRegistry {
    /** Route / screen key from app ([LocalOhosScrollJankPageName] + [TrackOhosScrollJankPageName]). */
    @Volatile
    var userPageName: String = ""

    /** Compose controller id for this scene (fallback when [userPageName] is blank). */
    @Volatile
    var controllerId: String = ""
}

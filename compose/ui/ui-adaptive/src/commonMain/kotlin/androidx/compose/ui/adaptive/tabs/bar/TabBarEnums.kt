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
/** Tab bar enums: selected indicator mode and bottom bar layout mode. */

package androidx.compose.ui.adaptive.tabs.bar

/** How a sub-tab indicates selection. */
enum class SelectedMode {
    /** Underline indicator. */
    INDICATOR,

    /** Background board highlight. */
    BOARD,
}

/** Icon and label arrangement for bottom/side tabs. */
enum class LayoutMode {
    /** Horizontal when container width > [BottomTabBarAutoLayoutThreshold], otherwise vertical. */
    AUTO,

    /** Icon above label. */
    VERTICAL,

    /** Icon to the left of label. */
    HORIZONTAL,
}

/** AUTO layout mode switch threshold in dp. */
val BottomTabBarAutoLayoutThreshold = 104

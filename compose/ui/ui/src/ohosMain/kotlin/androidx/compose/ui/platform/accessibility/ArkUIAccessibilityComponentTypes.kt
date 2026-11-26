/*
 * Copyright (C) 2025 Tencent. All rights reserved.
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

package androidx.compose.ui.platform.accessibility

internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_BUTTON = "Button"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_CHECKBOX = "Checkbox"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_RADIO_BUTTON = "Radio"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_SWITCH = "Switch"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_IMAGE = "Image"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_TAB = "Tab"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_SPINNER = "Spinner"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_TEXT_INPUT = "TextInput"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_TEXT = "Text"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_SLIDER = "Slider"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_PROGRESS = "Progress"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_LIST = "List"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_LIST_ITEM = "ListItem"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_PICKER = "Picker"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_CAROUSEL = "Carousel"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_HEADER = "Header"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_DIALOG = "Dialog"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_CUSTOM = "CustomFrameNode"
internal const val ARKUI_ACCESSIBILITY_COMPONENT_TYPE_UNKNOWN = "Unknown"

/**
 * Same fallback as the common branch of the in-repo Flutter OHOS bridge
 * `OhosAccessibilityBridge::FlutterSetElementInfoOperationActions`.
 * When [SemanticsActions.OnClick] has no label, CLICK uses the description below.
 */
internal const val ARKUI_ACCESSIBILITY_DEFAULT_CLICK_ACTION_DESCRIPTION = "点击动作"

/** Same bridge, textfield LONG_CLICK default when [SemanticsActions.OnLongClick] has no label. */
internal const val ARKUI_ACCESSIBILITY_DEFAULT_LONG_CLICK_ACTION_DESCRIPTION = "长按操作"

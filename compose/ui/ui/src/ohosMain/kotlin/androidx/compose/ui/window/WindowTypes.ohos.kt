/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.window

/**
 * Represents the window status type
 */
enum class WindowStatusType(val value: Int) {
    /**Represents APP undefined window mode*/
    UNDEFINED(0),
    /** Represents app full-screen mode, immersive*/
    FULL_SCREEN(1),
    /**Represents app window maximized mode*/
    MAXIMIZE(2),
    /**Represents app window minimized mode*/
    MINIMIZE(3),
    /**Represents app free-floating window mode*/
    FLOATING(4),
    /**Represents app split-screen mode*/
    SPLIT_SCREEN(5);

    companion object {
        /**Get the corresponding window state type based on the integer value*/
        fun fromValue(value: Int): WindowStatusType {
            return entries.find { it.value == value } ?: UNDEFINED
        }
    }
}

/**
 * Represents the system bar type
 */
enum class SystemBarType(val value: String) {
    /**Status bar*/
    STATUS("status"),
    /**Navigation bar*/
    NAVIGATION("navigation"),
    /**Navigation indicator*/
    NAVIGATION_INDICATOR("navigationIndicator")
}

/**
 * Represents the system bar properties for customization.
 *
 * HarmonyOS note: navigationBarColor, isNavigationBarLightIcon,
 * navigationBarContentColor and enableNavigationBarAnimation are not supported
 * on HarmonyOS devices at the platform capability level.
 */
data class SystemBarProperties(
    /**Status bar background color (hexadecimal color string, e.g., "#FF0000")*/
    val statusBarColor: String? = null,
    /**Whether the status bar icon is light-colored*/
    val isStatusBarLightIcon: Boolean? = null,
    /**Status bar content color (hexadecimal color string)*/
    val statusBarContentColor: String? = null,
    /**Navigation bar background color (hexadecimal color string). Not supported on HarmonyOS devices.*/
    val navigationBarColor: String? = null,
    /**Whether the navigation bar icon is light-colored. Not supported on HarmonyOS devices.*/
    val isNavigationBarLightIcon: Boolean? = null,
    /**Navigation bar content color (hexadecimal color string). Not supported on HarmonyOS devices.*/
    val navigationBarContentColor: String? = null,
    /**Whether status bar animation is enabled*/
    val enableStatusBarAnimation: Boolean? = null,
    /**Whether navigation bar animation is enabled. Not supported on HarmonyOS devices.*/
    val enableNavigationBarAnimation: Boolean? = null
)

data class TitleButtonRect(
    val left: Int = 0,
    val top: Int = 0,
    val width: Int = 0,
    val height: Int = 0
) {
    companion object {
        val Zero = TitleButtonRect(0, 0, 0, 0)
    }
}

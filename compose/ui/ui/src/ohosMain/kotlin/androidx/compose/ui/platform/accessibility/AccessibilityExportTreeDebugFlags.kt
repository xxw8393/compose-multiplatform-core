/*
 * Use of this source code is governed by the Apache 2.0 license.
 */

package androidx.compose.ui.platform.accessibility

import kotlin.concurrent.Volatile

/**
 * ExportTree / bindId verification switches.
 *
 * When OS has not shipped [OH_ArkUI_Accessibility_BindExportTree] yet, set
 * [accessibilityExportTreeBindDebugMode] to `true` in the app (e.g. demo Application) to enter
 * **maximized CMP-side verification**:
 * - Simulate Bound without calling native Bind/UnBind
 * - Expose placeholder bindId in Provider childIds
 * - Optionally allow the placeholder itself to take a11y focus so walk order can be checked
 *
 * After real OS Bind is available and validated, set back to **`false`** (product default).
 * Real OS symbols always take precedence: debug stub is used only when platform Bind is unsupported.
 */
@Volatile
var accessibilityExportTreeBindDebugMode: Boolean = false

/**
 * Only effective while [accessibilityExportTreeBindDebugMode] is true.
 * When true, Bound ExportTree placeholders are a11y-focusable so the slot position in the CMP
 * sequence can be verified without entering a real native subtree.
 */
@Volatile
var accessibilityExportTreeDebugFocusablePlaceholder: Boolean = true

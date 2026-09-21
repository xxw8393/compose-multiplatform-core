/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)

package androidx.compose.ui.test

import androidx.compose.material.Colors
import androidx.compose.material.lightColors
import androidx.compose.material.darkColors
import androidx.compose.material.contentColorFor
import androidx.compose.ui.graphics.Color

/**
 * Registers Compose Material instrumented test cases.
 *
 * Tests for Material theme APIs that can run without full composition:
 * Colors, content color resolution, theme configuration.
 */
object MaterialTestCases {

    fun registerAll() {
        registerColorsTests()
        registerContentColorTests()
        registerThemeConfigTests()
    }

    // ---- Colors tests ----

    private fun registerColorsTests() {
        ohosComputationTest("material.lightColors_defaults", "MaterialTests") {
            val colors = lightColors()

            assertEquals(Color.White, colors.background, "Light background should be White")
            assertEquals(Color.Black, colors.onBackground, "Light onBackground should be Black")
            assert(colors.isLight) { "lightColors().isLight should be true" }
        }

        ohosComputationTest("material.darkColors_defaults", "MaterialTests") {
            val colors = darkColors()

            assert(!colors.isLight) { "darkColors().isLight should be false" }
            assert(colors.background != Color.Unspecified) { "Dark background should be specified" }
        }

        ohosComputationTest("material.colors_custom_override", "MaterialTests") {
            val colors = lightColors(
                primary = Color(0xFF6200EE),
                secondary = Color(0xFF03DAC6)
            )

            assertEquals(Color(0xFF6200EE), colors.primary,
                "Primary should be overridden")
            assertEquals(Color(0xFF03DAC6), colors.secondary,
                "Secondary should be overridden")
        }

        ohosComputationTest("material.colors_copy", "MaterialTests") {
            val original = lightColors()
            val modified = original.copy(primary = Color.Red)

            assertEquals(Color.Red, modified.primary,
                "Copied primary should be Red")
            assertEquals(original.background, modified.background,
                "Background should be preserved from original")
        }
    }

    // ---- Content color tests ----

    private fun registerContentColorTests() {
        ohosComputationTest("material.contentColorFor_background", "MaterialTests") {
            val colors = lightColors()

            val contentColor = colors.contentColorFor(colors.primary)
            assert(contentColor != Color.Unspecified) {
                "Content color for primary should not be Unspecified"
            }
        }

        ohosComputationTest("material.primaryVariant_distinct", "MaterialTests") {
            val colors = lightColors()

            assert(colors.primaryVariant != colors.primary) {
                "primaryVariant should differ from primary"
            }
            assert(colors.secondaryVariant != colors.secondary) {
                "secondaryVariant should differ from secondary"
            }
        }
    }

    // ---- Theme configuration tests ----

    private fun registerThemeConfigTests() {
        ohosComputationTest("material.colors_property_access", "MaterialTests") {
            val colors = lightColors()

            // Verify all major color properties are accessible and non-null
            val props = listOf(
                colors.primary, colors.primaryVariant,
                colors.secondary, colors.secondaryVariant,
                colors.background, colors.surface,
                colors.error, colors.onPrimary,
                colors.onSecondary, colors.onBackground,
                colors.onSurface, colors.onError
            )
            assert(props.all { it != Color.Unspecified }) {
                "All default color properties should be specified"
            }
        }

        ohosComputationTest("material.surface_tint_application", "MaterialTests") {
            val colors = lightColors()

            assert(colors.surface != Color.Unspecified) { "Surface should be specified" }
            assert(colors.primary != Color.Unspecified) { "Primary should be specified" }
        }
    }

    // ---- Assertion helpers ----

    private fun assertEquals(expected: Int, actual: Int, message: String) {
        if (expected != actual) throw AssertionError("$message (expected=$expected, actual=$actual)")
    }

    private fun assertEquals(expected: Color, actual: Color, message: String) {
        if (expected != actual) throw AssertionError("$message (expected=$expected, actual=$actual)")
    }
}

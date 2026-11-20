/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.kruth.assertThat
import kotlin.test.Test

class SplitModeConfigValidatorTest {

    // region ratio parsing — valid values within range

    @Test
    fun validate_ratioOneToOne_returnsHalfWithoutWarnings() {
        val result = SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"ratio":"1|1"}"""))
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.wideSplit.ratio).isEqualTo(SplitModeConfig.SPLIT_RATIO)
        assertThat(result.warnings.none { it.contains("ratio") }).isTrue()
    }

    @Test
    fun validate_ratioOneToTwo_returnsMinWithoutWarnings() {
        val result = SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"ratio":"1|2"}"""))
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.wideSplit.ratio).isEqualTo(SplitModeConfig.MIN_SPLIT_RATIO)
        assertThat(result.warnings.none { it.contains("ratio") }).isTrue()
    }

    @Test
    fun validate_ratioTwoToOne_returnsMaxWithoutWarnings() {
        val result = SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"ratio":"2|1"}"""))
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.wideSplit.ratio).isEqualTo(SplitModeConfig.MAX_SPLIT_RATIO)
        assertThat(result.warnings.none { it.contains("ratio") }).isTrue()
    }

    // endregion

    // region ratio parsing — out of range, clamped with warning

    @Test
    fun validate_ratioOneToTen_clampsToMinWithWarning() {
        val result = SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"ratio":"1|10"}"""))
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.wideSplit.ratio).isEqualTo(SplitModeConfig.MIN_SPLIT_RATIO)
        assertThat(result.warnings.any { it.contains("clamped") }).isTrue()
    }

    @Test
    fun validate_ratioTenToOne_clampsToMaxWithWarning() {
        val result = SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"ratio":"10|1"}"""))
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.wideSplit.ratio).isEqualTo(SplitModeConfig.MAX_SPLIT_RATIO)
        assertThat(result.warnings.any { it.contains("clamped") }).isTrue()
    }

    // endregion

    // region ratio parsing — invalid inputs, fall back to 1:1 with warning

    @Test
    fun validate_ratioInvalidFormat_fallsBackWithWarning() {
        val result = SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"ratio":"abc"}"""))
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.wideSplit.ratio).isEqualTo(SplitModeConfig.SPLIT_RATIO)
        assertThat(result.warnings.any { it.contains("format") }).isTrue()
    }

    @Test
    fun validate_ratioNonString_fallsBackWithWarning() {
        val result = SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"ratio":123}"""))
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.wideSplit.ratio).isEqualTo(SplitModeConfig.SPLIT_RATIO)
        assertThat(result.warnings.any { it.contains("ratio string") }).isTrue()
    }

    @Test
    fun validate_ratioMissing_defaultsToHalfWithoutWarning() {
        val result =
            SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"isDraggable":"true"}"""))
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.wideSplit.ratio).isEqualTo(SplitModeConfig.SPLIT_RATIO)
        assertThat(result.warnings.none { it.contains("ratio") }).isTrue()
    }

    // endregion

    // region isDraggable parsing

    @Test
    fun validate_isDraggableTrue_setsTrue() {
        val result =
            SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"isDraggable":"true"}"""))
        assertThat(result.config!!.wideSplit.isDraggable).isTrue()
    }

    @Test
    fun validate_isDraggableFalse_setsFalse() {
        val result =
            SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"isDraggable":"false"}"""))
        assertThat(result.config!!.wideSplit.isDraggable).isFalse()
    }

    @Test
    fun validate_isDraggableInvalid_fallsBackToFalseWithWarning() {
        val result =
            SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"isDraggable":"yes"}"""))
        assertThat(result.config!!.wideSplit.isDraggable).isFalse()
        assertThat(result.warnings.any { it.contains("isDraggable") }).isTrue()
    }

    // endregion

    // region split pane object parsing

    @Test
    fun validate_wideSplitNotObject_defaultsWithOptionsWarning() {
        val result = SplitModeConfigValidator.validate(mapOf("wideSplit" to """"not an object""""))
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.wideSplit).isEqualTo(SplitPaneOptions())
        assertThat(result.warnings.any { it.contains("must be an object") }).isTrue()
    }

    @Test
    fun validate_wideSplitNull_returnsDefaultOptions() {
        val result = SplitModeConfigValidator.validate(mapOf<String, String>())
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.wideSplit).isEqualTo(SplitPaneOptions())
    }

    @Test
    fun validate_unknownFieldInSplitPane_emitsWarning() {
        val result =
            SplitModeConfigValidator.validate(mapOf("wideSplit" to """{"unknown":"value"}"""))
        assertThat(result.warnings.any { it.contains("Unknown config field 'wideSplit.unknown'") })
            .isTrue()
    }

    @Test
    fun validate_squareSplitParsedIndependentlyFromWideSplit() {
        val result =
            SplitModeConfigValidator.validate(
                mapOf("wideSplit" to """{"ratio":"1|2"}""", "squareSplit" to """{"ratio":"2|1"}""")
            )
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.wideSplit.ratio).isEqualTo(SplitModeConfig.MIN_SPLIT_RATIO)
        assertThat(result.config.squareSplit.ratio).isEqualTo(SplitModeConfig.MAX_SPLIT_RATIO)
    }

    // endregion

    // region enableInSplitScreen parsing

    @Test
    fun validate_enableInSplitScreenMissing_defaultsToFalse() {
        val result = SplitModeConfigValidator.validate(emptyMap())
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.enableInSplitScreen).isFalse()
    }

    @Test
    fun validate_enableInSplitScreenTrue_setsTrue() {
        val result = SplitModeConfigValidator.validate(mapOf("enableInSplitScreen" to "true"))
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.enableInSplitScreen).isTrue()
    }

    @Test
    fun validate_enableInSplitScreenInvalid_fallsBackWithoutInvalidatingConfig() {
        val result =
            SplitModeConfigValidator.validate(
                mapOf("enableWideWindowSplit" to "true", "enableInSplitScreen" to "yes")
            )
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.enableWideWindowSplit).isTrue()
        assertThat(result.config.enableInSplitScreen).isFalse()
        assertThat(result.warnings.any { it.contains("enableInSplitScreen") }).isTrue()
    }

    // endregion

    // region full validation

    @Test
    fun validate_unknownTopLevelField_emitsWarning() {
        val result = SplitModeConfigValidator.validate(mapOf("unknownField" to "\"value\""))
        assertThat(result.warnings.any { it.contains("Unknown config field 'unknownField'") })
            .isTrue()
    }

    @Test
    fun validate_validFullConfig_returnsConfigWithoutErrors() {
        val result =
            SplitModeConfigValidator.validate(
                mapOf(
                    "enableWideWindowSplit" to "true",
                    "enableSquareWindowSplit" to "false",
                    "wideSplit" to """{"ratio":"1|1","isDraggable":"true"}""",
                    "squareSplit" to """{"ratio":"2|1","isDraggable":"false"}""",
                    "homePage" to """"home"""",
                    "fullScreenPages" to """["page1","page2"]""",
                    "enableReducedContainerSize" to "true",
                    "supportLandscapeFullscreen" to "false",
                )
            )
        assertThat(result.errors).isEmpty()
        val config = result.config!!
        assertThat(config.enableWideWindowSplit).isTrue()
        assertThat(config.enableSquareWindowSplit).isFalse()
        assertThat(config.wideSplit.ratio).isEqualTo(SplitModeConfig.SPLIT_RATIO)
        assertThat(config.wideSplit.isDraggable).isTrue()
        assertThat(config.squareSplit.ratio).isEqualTo(SplitModeConfig.MAX_SPLIT_RATIO)
        assertThat(config.squareSplit.isDraggable).isFalse()
        assertThat(config.homePage).isEqualTo("home")
        assertThat(config.fullScreenPages).containsExactly("page1", "page2").inOrder()
        assertThat(config.enableReducedContainerSize).isTrue()
        assertThat(config.supportLandscapeFullscreen).isFalse()
    }

    // endregion
}

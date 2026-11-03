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

package androidx.navigation3.splitmode

import androidx.compose.ui.graphics.Color
import androidx.kruth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class SplitModeConfigValidatorTest {

    private fun validate(vararg pairs: Pair<String, String>): SplitModeConfigValidator.ValidationResult {
        return SplitModeConfigValidator.validate(mapOf(*pairs))
    }

    private fun validateColor(rawColorJson: String): SplitModeConfigValidator.ValidationResult {
        return validate("enableWideWindowSplit" to "true", "splitDividerColor" to rawColorJson)
    }

    // ------------------------------------------------------------------
    // parseColorString — valid hex
    // ------------------------------------------------------------------

    @Test
    fun validAARRGGBB_withHashPrefix_parsesSuccessfully() {
        val result = validateColor("""{"light":"#33000000","dark":"#33FFFFFF"}""")
        assertThat(result.errors).isEmpty()
        val color = result.config?.splitDividerColor
        assertThat(color).isNotNull()
        assertThat(color!!.light).isEqualTo(Color(0x33000000))
        assertThat(color.dark).isEqualTo(Color(0x33FFFFFF))
    }

    @Test
    fun validAARRGGBB_withoutHashPrefix_parsesSuccessfully() {
        val result = validateColor("""{"light":"33000000","dark":"33FFFFFF"}""")
        assertThat(result.errors).isEmpty()
        val color = result.config?.splitDividerColor
        assertThat(color).isNotNull()
        assertThat(color!!.light).isEqualTo(Color(0x33000000))
        assertThat(color.dark).isEqualTo(Color(0x33FFFFFF))
    }

    @Test
    fun validAARRGGBB_with0xPrefix_parsesSuccessfully() {
        val result = validateColor("""{"light":"0x33000000","dark":"0x33FFFFFF"}""")
        assertThat(result.errors).isEmpty()
        val color = result.config?.splitDividerColor
        assertThat(color).isNotNull()
        assertThat(color!!.light).isEqualTo(Color(0x33000000))
        assertThat(color.dark).isEqualTo(Color(0x33FFFFFF))
    }

    // ------------------------------------------------------------------
    // parseColorString — invalid hex
    // ------------------------------------------------------------------

    @Test
    fun invalidHex_wrongLength6_degradesToNullButDoesNotRejectConfig() {
        val result = validateColor("""{"light":"#FF0000","dark":"#00FF00"}""")
        assertThat(result.errors).isEmpty()
        assertThat(result.config).isNotNull()
        assertThat(result.config!!.splitDividerColor).isNull()
        assertThat(result.warnings).isNotEmpty()
    }

    @Test
    fun invalidHex_nonHexCharacters_degradesToNullButDoesNotRejectConfig() {
        val result = validateColor("""{"light":"red","dark":"blue"}""")
        assertThat(result.errors).isEmpty()
        assertThat(result.config).isNotNull()
        assertThat(result.config!!.splitDividerColor).isNull()
        assertThat(result.warnings).isNotEmpty()
    }

    @Test
    fun invalidHex_emptyString_degradesToNull() {
        val result = validateColor("""{"light":"","dark":""}""")
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.splitDividerColor).isNull()
    }

    // ------------------------------------------------------------------
    // parseSplitDividerColorField — light/dark both null/missing
    // ------------------------------------------------------------------

    @Test
    fun bothLightAndDarkNull_returnsNullColor() {
        val result = validateColor("""{"light":null,"dark":null}""")
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.splitDividerColor).isNull()
    }

    @Test
    fun bothLightAndDarkMissing_returnsNullColor() {
        val result = validateColor("""{}""")
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.splitDividerColor).isNull()
    }

    @Test
    fun onlyLightProvided_darkIsNullOrFallback() {
        val result = validateColor("""{"light":"#33000000"}""")
        assertThat(result.errors).isEmpty()
        val color = result.config!!.splitDividerColor
        assertThat(color).isNotNull()
        assertThat(color!!.light).isEqualTo(Color(0x33000000))
        assertThat(color.dark).isNull()
    }

    @Test
    fun onlyDarkProvided_lightIsNull() {
        val result = validateColor("""{"dark":"#33FFFFFF"}""")
        assertThat(result.errors).isEmpty()
        val color = result.config!!.splitDividerColor
        assertThat(color).isNotNull()
        assertThat(color!!.dark).isEqualTo(Color(0x33FFFFFF))
        assertThat(color.light).isNull()
    }

    // ------------------------------------------------------------------
    // parseSplitDividerColorField — object-level errors
    // ------------------------------------------------------------------

    @Test
    fun splitDividerColorNotAnObject_addsWarningReturnsNull() {
        val result = validateColor(""""not-an-object"""")
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.splitDividerColor).isNull()
        assertThat(result.warnings).isNotEmpty()
    }

    @Test
    fun splitDividerColorIsNull_returnsNullColor() {
        val result = validate("enableWideWindowSplit" to "true", "splitDividerColor" to "null")
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.splitDividerColor).isNull()
    }

    @Test
    fun splitDividerColorMissing_returnsNullColor() {
        val result = validate("enableWideWindowSplit" to "true")
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.splitDividerColor).isNull()
    }

    // ------------------------------------------------------------------
    // parseSplitDividerColorField — unknown keys
    // ------------------------------------------------------------------

    @Test
    fun unknownKeysInColorObject_produceWarningsButDoesNotReject() {
        val result = validateColor("""{"light":"#33000000","unknown":"#12345678"}""")
        assertThat(result.errors).isEmpty()
        val color = result.config!!.splitDividerColor
        assertThat(color).isNotNull()
        assertThat(color!!.light).isEqualTo(Color(0x33000000))
    }

    // ------------------------------------------------------------------
    // One side valid, one side invalid
    // ------------------------------------------------------------------

    @Test
    fun lightValidDarkInvalid_onlyDarkDegrades() {
        val result = validateColor("""{"light":"#33000000","dark":"invalid"}""")
        assertThat(result.errors).isEmpty()
        val color = result.config!!.splitDividerColor
        assertThat(color).isNotNull()
        assertThat(color!!.light).isEqualTo(Color(0x33000000))
        assertThat(color.dark).isNull()
    }

    @Test
    fun lightInvalidDarkValid_onlyLightDegrades() {
        val result = validateColor("""{"light":"invalid","dark":"#33FFFFFF"}""")
        assertThat(result.errors).isEmpty()
        val color = result.config!!.splitDividerColor
        assertThat(color).isNotNull()
        assertThat(color!!.dark).isEqualTo(Color(0x33FFFFFF))
        assertThat(color.light).isNull()
    }

    // ------------------------------------------------------------------
    // Boolean field null handling — must reject entire config
    // ------------------------------------------------------------------

    @Test
    fun booleanFieldNull_rejectsEntireConfig() {
        val result = validate(
            "enableWideWindowSplit" to "null",
            "homePage" to "\"HomePage\""
        )
        assertThat(result.config).isNull()
        assertThat(result.errors).isNotEmpty()
    }

    @Test
    fun disablePlaceholderNull_rejectsEntireConfig() {
        val result = validate(
            "enableWideWindowSplit" to "true",
            "disablePlaceholder" to "null"
        )
        assertThat(result.config).isNull()
        assertThat(result.errors).isNotEmpty()
    }

    @Test
    fun disableDividerNull_rejectsEntireConfig() {
        val result = validate(
            "enableWideWindowSplit" to "true",
            "disableDivider" to "null"
        )
        assertThat(result.config).isNull()
        assertThat(result.errors).isNotEmpty()
    }

    // ------------------------------------------------------------------
    // String field null handling — should NOT reject config
    // ------------------------------------------------------------------

    @Test
    fun homeNavigationIdNull_doesNotRejectConfig() {
        val result = validate(
            "enableWideWindowSplit" to "true",
            "homeNavigationId" to "null"
        )
        assertThat(result.errors).isEmpty()
        assertThat(result.config).isNotNull()
        assertThat(result.config!!.homeNavigationId).isNull()
    }

    @Test
    fun homeNavigationIdBlankString_treatedAsNull() {
        val result = validate(
            "enableWideWindowSplit" to "true",
            "homeNavigationId" to "\"  \""
        )
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.homeNavigationId).isNull()
    }

    @Test
    fun homeNavigationIdValidString_parsedCorrectly() {
        val result = validate(
            "enableWideWindowSplit" to "true",
            "homeNavigationId" to "\"my_nav_id\""
        )
        assertThat(result.errors).isEmpty()
        assertThat(result.config!!.homeNavigationId).isEqualTo("my_nav_id")
    }

    // ------------------------------------------------------------------
    // Full config with all four new fields
    // ------------------------------------------------------------------

    @Test
    fun allFourNewFieldsValid_parsesSuccessfully() {
        val result = validate(
            "enableWideWindowSplit" to "true",
            "homePage" to "\"HomePage\"",
            "homeNavigationId" to "\"my_nav_id\"",
            "disablePlaceholder" to "true",
            "disableDivider" to "false",
            "splitDividerColor" to """{"light":"#33000000","dark":"#33FFFFFF"}"""
        )
        assertThat(result.errors).isEmpty()
        val config = result.config!!
        assertThat(config.homeNavigationId).isEqualTo("my_nav_id")
        assertThat(config.disablePlaceholder).isTrue()
        assertThat(config.disableDivider).isFalse()
        assertThat(config.splitDividerColor?.light).isEqualTo(Color(0x33000000))
        assertThat(config.splitDividerColor?.dark).isEqualTo(Color(0x33FFFFFF))
    }
}

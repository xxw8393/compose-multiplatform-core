/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for the page-flow config field parsing ([SplitModePageFlowFields]),
 * which lives in the HarmonyOS source set per the platform-boundary design.
 */
class SplitModePageFlowFieldsTest {

    // ── mode ───────────────────────────────────────────────────────────────────

    @Test
    fun parseModeField_defaultsToNavigationWhenAbsent() {
        val warnings = mutableListOf<String>()
        val mode = SplitModePageFlowFields.parseModeField(emptyMap(), warnings)
        assertEquals(SplitModePageFlow.MODE_NAVIGATION, mode)
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun parseModeField_shoppingWhen0() {
        val warnings = mutableListOf<String>()
        val mode = SplitModePageFlowFields.parseModeField(mapOf("mode" to "0"), warnings)
        assertEquals(SplitModePageFlow.MODE_SHOPPING, mode)
    }

    @Test
    fun parseModeField_navigationWhen1() {
        val warnings = mutableListOf<String>()
        val mode = SplitModePageFlowFields.parseModeField(mapOf("mode" to "1"), warnings)
        assertEquals(SplitModePageFlow.MODE_NAVIGATION, mode)
    }

    @Test
    fun parseModeField_degradesToNavigationOnIllegalValue() {
        val warnings = mutableListOf<String>()
        val mode = SplitModePageFlowFields.parseModeField(mapOf("mode" to "2"), warnings)
        assertEquals(SplitModePageFlow.MODE_NAVIGATION, mode)
        assertTrue(warnings.isNotEmpty())
    }

    @Test
    fun parseModeField_degradesOnStringCart() {
        val warnings = mutableListOf<String>()
        val mode = SplitModePageFlowFields.parseModeField(mapOf("mode" to "\"cart\""), warnings)
        assertEquals(SplitModePageFlow.MODE_NAVIGATION, mode)
        assertTrue(warnings.isNotEmpty())
    }

    // ── relatedPage ────────────────────────────────────────────────────────────

    @Test
    fun parseRelatedPageField_nullWhenNoHomePage() {
        val warnings = mutableListOf<String>()
        val result = SplitModePageFlowFields.parseRelatedPageField(
            mapOf("relatedPage" to "\"ShoppingPage\""),
            homePage = null,
            warnings = warnings,
        )
        assertNull(result)
        assertTrue(warnings.isNotEmpty())
    }

    @Test
    fun parseRelatedPageField_nullWhenHasParams() {
        val warnings = mutableListOf<String>()
        val result = SplitModePageFlowFields.parseRelatedPageField(
            mapOf("relatedPage" to "\"ShoppingPage?id=1\""),
            homePage = "HomePage",
            warnings = warnings,
        )
        assertNull(result)
        assertTrue(warnings.isNotEmpty())
    }

    @Test
    fun parseRelatedPageField_validWhenStringAndHomePagePresent() {
        val warnings = mutableListOf<String>()
        val result = SplitModePageFlowFields.parseRelatedPageField(
            mapOf("relatedPage" to "\"ShoppingPage\""),
            homePage = "HomePage",
            warnings = warnings,
        )
        assertEquals("ShoppingPage", result)
    }
}

/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.navigation3.runtime.NavEntry
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Table-driven tests for the page-flow selection logic.
 *
 * Covers the prescribed shopping scenario, related page injection, transition
 * page right-replace, page-pairs matching (forward/back/wildcard/unmatched),
 * and field-level silent degradation.
 */
@Suppress("unused")
class SplitModePageFlowTest {

    @AfterTest
    fun tearDown() {
        SplitModePaneNavigationTracker.resetForTests()
        SplitFlowBlankLog.resetForTests()
    }

    // ── Test helpers ──────────────────────────────────────────────────────────

    private fun entry(name: String): NavEntry<String> =
        NavEntry(key = name, contentKey = name) {}

    private fun entries(vararg names: String): List<NavEntry<String>> =
        names.map { entry(it) }

    /** Asserts the entry's contentKey matches the expected name. */
    private fun assertEntryKey(expected: String, entry: NavEntry<String>) {
        assertEquals(expected, entry.contentKey)
    }

    private fun shoppingConfig(
        homePage: String? = "HomePage",
        relatedPage: String? = "ShoppingPage",
        transPages: List<String> = listOf("page3"),
    ) = SplitModeConfig(
        enableWideWindowSplit = true,
        homePage = homePage,
        mode = SplitModePageFlow.MODE_SHOPPING,
        relatedPage = relatedPage,
        transPages = transPages,
    )

    private fun navConfig(
        homePage: String? = "HomePage",
        pagePairs: List<SplitModePagePair> = emptyList(),
    ) = SplitModeConfig(
        enableWideWindowSplit = true,
        homePage = homePage,
        mode = SplitModePageFlow.MODE_NAVIGATION,
        pagePairs = pagePairs,
    )

    // ── Shopping selection ────────────────────────────────────────────────────

    @Test
    fun shopping_singleEntry_leftIsCurrent_rightIsNull() {
        val config = shoppingConfig()
        val entries = entries("HomePage")
        val state = resolveShoppingTwoPaneState(entries, config)
        assertEntryKey("HomePage", state.leftEntry)
        assertNull(state.rightEntry)
    }

    @Test
    fun shopping_twoEntries_leftIsPrevious_rightIsLatest() {
        val config = shoppingConfig()
        val entries = entries("HomePage", "ShoppingPage")
        val state = resolveShoppingTwoPaneState(entries, config)
        assertEquals("HomePage", state.leftEntry.contentKey)
        assertEquals("ShoppingPage", state.rightEntry?.contentKey)
    }

    @Test
    fun shopping_forward_pushLeft_leftIsPrevious_rightIsLatest() {
        val config = shoppingConfig()
        val entries = entries("HomePage", "ShoppingPage", "page1")
        val state = resolveShoppingTwoPaneState(entries, config)
        assertEquals("ShoppingPage", state.leftEntry.contentKey)
        assertEquals("page1", state.rightEntry?.contentKey)
    }

    @Test
    fun shopping_deepForward_leftIsPage1_rightIsPage2() {
        val config = shoppingConfig()
        val entries = entries("HomePage", "ShoppingPage", "page1", "page2")
        val state = resolveShoppingTwoPaneState(entries, config)
        assertEquals("page1", state.leftEntry.contentKey)
        assertEquals("page2", state.rightEntry?.contentKey)
    }

    @Test
    fun shopping_enterTransitionPage_stillPushLeft() {
        val config = shoppingConfig()
        // [..., page2, page3] → left=page2, right=page3 (entering transition page is normal push-left)
        val entries = entries("HomePage", "ShoppingPage", "page1", "page2", "page3")
        val state = resolveShoppingTwoPaneState(entries, config)
        assertEquals("page2", state.leftEntry.contentKey)
        assertEquals("page3", state.rightEntry?.contentKey)
    }

    @Test
    fun shopping_transitionPageRaisesNewPage_rightReplace_leftStaysPage2() {
        val config = shoppingConfig()
        // [..., page2, page3, page4] → page3 is transition page, skipped for left
        val entries = entries("HomePage", "ShoppingPage", "page1", "page2", "page3", "page4")
        val state = resolveShoppingTwoPaneState(entries, config)
        assertEquals("page2", state.leftEntry.contentKey)
        assertEquals("page4", state.rightEntry?.contentKey)
    }

    @Test
    fun shopping_afterTransitionPageReplaced_nextForwardResumesPushLeft() {
        val config = shoppingConfig()
        // page4 is not a transition page → next push resumes: left=page4, right=page5
        val entries = entries("HomePage", "ShoppingPage", "page1", "page2", "page3", "page4", "page5")
        val state = resolveShoppingTwoPaneState(entries, config)
        assertEquals("page4", state.leftEntry.contentKey)
        assertEquals("page5", state.rightEntry?.contentKey)
    }

    @Test
    fun shopping_sameLeftRightContentKey_rightClearedToNull() {
        val config = shoppingConfig()
        val entries = entries("page1", "page1")
        val state = resolveShoppingTwoPaneState(entries, config)
        assertEquals("page1", state.leftEntry.contentKey)
        assertNull(state.rightEntry)
    }

    // ── Transition page detection ──────────────────────────────────────────────

    @Test
    fun isTransPage_trueForConfiguredTransitionPage() {
        val config = shoppingConfig()
        assertTrue(isTransPage(entry("page3"), config))
    }

    @Test
    fun isTransPage_falseForNonTransitionPage() {
        val config = shoppingConfig()
        assertFalse(isTransPage(entry("page1"), config))
    }

    @Test
    fun isTransPage_emptyInNavigationMode() {
        val config = navConfig().copy(transPages = listOf("page3"))
        // Navigation mode: effectiveTransPages is empty
        assertFalse(isTransPage(entry("page3"), config))
    }

    // ── Mode-derived effective fields ──────────────────────────────────────────

    @Test
    fun isShoppingMode_trueWhenMode0() {
        assertTrue(shoppingConfig().isShoppingMode)
    }

    @Test
    fun isShoppingMode_falseWhenMode1() {
        assertFalse(navConfig().isShoppingMode)
    }

    @Test
    fun effectiveTransPages_emptyInNavigationMode() {
        val config = navConfig().copy(transPages = listOf("page3"))
        assertEquals(emptyList<String>(), config.effectiveTransPages)
    }

    @Test
    fun effectivePagePairs_emptyInShoppingMode() {
        val config = shoppingConfig().copy(pagePairs = listOf(SplitModePagePair("A", "B")))
        assertEquals(emptyList<SplitModePagePair>(), config.effectivePagePairs)
    }

    @Test
    fun effectiveRelatedPage_nullWhenNoHomePage() {
        val config = SplitModeConfig(
            mode = SplitModePageFlow.MODE_SHOPPING,
            relatedPage = "ShoppingPage",
            homePage = null,
        )
        assertNull(config.effectiveRelatedPage)
    }

    @Test
    fun effectiveRelatedPage_nullWhenHasParams() {
        val config = SplitModeConfig(
            mode = SplitModePageFlow.MODE_SHOPPING,
            homePage = "HomePage",
            relatedPage = "ShoppingPage?id=1",
        )
        assertNull(config.effectiveRelatedPage)
    }

    @Test
    fun effectiveRelatedPage_nullWhenNotShoppingMode() {
        val config = navConfig(homePage = "HomePage").copy(relatedPage = "ShoppingPage")
        assertNull(config.effectiveRelatedPage)
    }

    // ── Page name normalization ───────────────────────────────────────────────

    @Test
    fun normalizeSplitPageName_trimsAndLowercases() {
        assertEquals("homepage", normalizeSplitPageName(" HomePage "))
        assertEquals("shoppingpage", normalizeSplitPageName("ShoppingPage"))
    }

    @Test
    fun pageNamesMatch_caseInsensitive() {
        val e = entry("HomePage")
        assertTrue(pageNamesMatch(e, "homepage"))
        assertTrue(pageNamesMatch(e, "HOMEPAGE"))
        assertFalse(pageNamesMatch(e, "ShoppingPage"))
    }

    // ── Page pairs matching ───────────────────────────────────────────────────

    @Test
    fun matchesPagePair_forwardHit() {
        val pairs = listOf(SplitModePagePair("ListPage", "DetailPage"))
        assertTrue(matchesPagePair(entry("ListPage"), entry("DetailPage"), pairs))
    }

    @Test
    fun matchesPagePair_reverseDoesNotHit() {
        val pairs = listOf(SplitModePagePair("ListPage", "DetailPage"))
        assertFalse(matchesPagePair(entry("DetailPage"), entry("ListPage"), pairs))
    }

    @Test
    fun matchesPagePair_wildcardToMatchesAnyTarget() {
        val pairs = listOf(SplitModePagePair("ListPage", SplitModePagePair.WILDCARD))
        assertTrue(matchesPagePair(entry("ListPage"), entry("Anything"), pairs))
        assertTrue(matchesPagePair(entry("ListPage"), entry("DetailPage"), pairs))
    }

    @Test
    fun matchesPagePair_unmatchedFrom() {
        val pairs = listOf(SplitModePagePair("ListPage", "DetailPage"))
        assertFalse(matchesPagePair(entry("OtherPage"), entry("DetailPage"), pairs))
    }

    // ── Navigation (page pairs) selection ──────────────────────────────────────

    @Test
    fun navigation_pairsHit_leftFrom_rightTo() {
        val config = navConfig(
            pagePairs = listOf(SplitModePagePair("ListPagePair", "DetailPagePair")),
        )
        val entries = entries("HomePage", "ListPagePair", "DetailPagePair")
        val state = resolveNavigationTwoPaneState(entries, config)
        assertEquals("ListPagePair", state.leftEntry.contentKey)
        assertEquals("DetailPagePair", state.rightEntry?.contentKey)
        assertTrue(state.useTwoPane)
    }

    @Test
    fun navigation_pairsUnmatched_singlePane() {
        val config = navConfig(
            pagePairs = listOf(SplitModePagePair("ListPagePair", "DetailPagePair")),
        )
        // DetailPagePair -> OtherPage does not match ListPagePair -> DetailPagePair
        val entries = entries("HomePage", "ListPagePair", "DetailPagePair", "OtherPage")
        val state = resolveNavigationTwoPaneState(entries, config)
        assertEquals("OtherPage", state.leftEntry.contentKey)
        assertNull(state.rightEntry)
        assertFalse(state.useTwoPane)
    }

    @Test
    fun navigation_noPairs_homeAnchor() {
        val config = navConfig(homePage = "HomePage")
        val entries = entries("HomePage", "DetailPage")
        val state = resolveNavigationTwoPaneState(entries, config)
        assertEquals("HomePage", state.leftEntry.contentKey)
        assertEquals("DetailPage", state.rightEntry?.contentKey)
    }

    @Test
    fun navigation_pairsHitWithWildcard() {
        val config = navConfig(
            pagePairs = listOf(SplitModePagePair("ListPagePair", SplitModePagePair.WILDCARD)),
        )
        val entries = entries("HomePage", "ListPagePair", "AnyTarget")
        val state = resolveNavigationTwoPaneState(entries, config)
        assertEquals("ListPagePair", state.leftEntry.contentKey)
        assertEquals("AnyTarget", state.rightEntry?.contentKey)
        assertTrue(state.useTwoPane)
    }

    // ── resolveTwoPaneState routing by mode ────────────────────────────────────

    @Test
    fun resolveTwoPaneState_shoppingRouteWhenMode0() {
        val config = shoppingConfig()
        val entries = entries("HomePage", "ShoppingPage", "page1")
        val state = resolveTwoPaneState(entries, config)
        assertEquals("ShoppingPage", state.leftEntry.contentKey)
        assertEquals("page1", state.rightEntry?.contentKey)
    }

    @Test
    fun resolveTwoPaneState_navigationRouteWhenMode1() {
        val config = navConfig(
            pagePairs = listOf(SplitModePagePair("ListPagePair", "DetailPagePair")),
        )
        val entries = entries("HomePage", "ListPagePair", "DetailPagePair")
        val state = resolveTwoPaneState(entries, config)
        assertEquals("ListPagePair", state.leftEntry.contentKey)
        assertEquals("DetailPagePair", state.rightEntry?.contentKey)
    }

    // ── Config field parsing & degradation ────────────────────────────────────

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

    // ── SplitModePagePair ──────────────────────────────────────────────────────

    @Test
    fun pagePair_wildcardConstant() {
        assertEquals("*", SplitModePagePair.WILDCARD)
    }

    @Test
    fun pagePair_dataClassEquality() {
        val p1 = SplitModePagePair("A", "B")
        val p2 = SplitModePagePair("A", "B")
        assertEquals(p1, p2)
    }
}

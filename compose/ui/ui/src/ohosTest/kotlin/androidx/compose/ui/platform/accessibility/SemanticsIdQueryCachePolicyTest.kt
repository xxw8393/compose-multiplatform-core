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

package androidx.compose.ui.platform.accessibility

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Regression for Inspect UI Viewer FindById: after structure-only soft-invalidate, the same
 * semantics id must not keep serving the previous ContentDescription (play→pause).
 * Content-dirty → prefer live and refresh that map entry only (not full-table warm).
 *
 * Bulk visual/DFS order must not live-walk per id (THREAD_BLOCK_6S after soft-invalidate).
 */
class SemanticsIdQueryCachePolicyTest {

    @Test
    fun contentInvalidated_singleIdQuery_allowsLiveResolve() {
        assertTrue(
            shouldLiveResolveSemanticsId(
                contentInvalidated = true,
                inBulkTraversal = false,
            ),
        )
    }

    @Test
    fun contentInvalidated_bulkTraversal_forbidsLiveResolve() {
        assertFalse(
            shouldLiveResolveSemanticsId(
                contentInvalidated = true,
                inBulkTraversal = true,
            ),
        )
    }

    @Test
    fun contentValid_neverLiveResolvesForPolicyGate() {
        assertFalse(
            shouldLiveResolveSemanticsId(
                contentInvalidated = false,
                inBulkTraversal = false,
            ),
        )
        assertFalse(
            shouldLiveResolveSemanticsId(
                contentInvalidated = false,
                inBulkTraversal = true,
            ),
        )
    }

    @Test
    fun contentInvalidated_prefersLiveDescriptionForSameId() {
        val cachedPlay = "Play"
        val livePause = "Pause"
        assertSame(
            livePause,
            selectSemanticsNodeForIdQuery(
                contentInvalidated = true,
                cached = cachedPlay,
                live = livePause,
            ),
        )
    }

    @Test
    fun contentInvalidated_doesNotFallBackToStaleCachedDescription() {
        assertNull(
            selectSemanticsNodeForIdQuery(
                contentInvalidated = true,
                cached = "Play",
                live = null,
            ),
        )
    }

    @Test
    fun contentValid_reusesCachedForGeometryOnlyPath() {
        val cached = "Play"
        assertSame(
            cached,
            selectSemanticsNodeForIdQuery(
                contentInvalidated = false,
                cached = cached,
                live = "Pause",
            ),
        )
    }

    @Test
    fun contentValid_fallsBackToLiveWhenCacheMiss() {
        assertEquals(
            "Pause",
            selectSemanticsNodeForIdQuery(
                contentInvalidated = false,
                cached = null,
                live = "Pause",
            ),
        )
    }
}

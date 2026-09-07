/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.graphics.layer

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.InternalComposeUiApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Surface
import org.jetbrains.skia.impl.use

@OptIn(InternalComposeApi::class, InternalComposeUiApi::class)
class OhosLayerSnapshotCacheTest {
    @AfterTest
    fun tearDown() {
        OhosOffscreenSnapshotBudget.clear()
        OhosOffscreenSnapshotBudget.maxSizeBytes = 0L
    }

    @Test
    fun replacingKeyReleasesPreviousBudgetEntry() {
        OhosOffscreenSnapshotBudget.maxSizeBytes = 64L
        val cache = OhosLayerSnapshotCache()
        val first = cache.put("key", createImage(), 1, 1)
        val second = cache.put("key", createImage(), 1, 1)

        assertEquals(1, cache.entryCount)
        assertEquals(1, OhosOffscreenSnapshotBudget.entryCount)
        assertFalse(cache.use(first) {})
        assertTrue(cache.use(second) {})
    }

    @Test
    fun prunesIndexAfterBudgetEviction() {
        OhosOffscreenSnapshotBudget.maxSizeBytes = 4L
        val cache = OhosLayerSnapshotCache()
        cache.put("first", createImage(), 1, 1)
        cache.put("second", createImage(), 1, 1)

        assertEquals(2, cache.entryCount)
        assertFalse(cache.get("first")?.let { cache.use(it) {} } ?: false)
        assertEquals(1, cache.pruneReleasedEntries())
        assertEquals(1, cache.entryCount)
        assertNull(cache.get("first"))
        assertTrue(cache.get("second")?.let { cache.use(it) {} } == true)
    }

    private fun createImage() =
        Surface.makeRasterN32Premul(1, 1).use { surface ->
            surface.makeImageSnapshot()
        }
}

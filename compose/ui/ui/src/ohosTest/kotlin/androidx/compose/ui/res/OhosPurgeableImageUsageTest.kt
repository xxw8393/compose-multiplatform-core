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
package androidx.compose.ui.res

import androidx.compose.ui.node.LayoutNode
import androidx.compose.ui.platform.PurgeableStartupPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PurgeableStartupPolicyTest {
    @Test
    fun defaultPolicySendsTrueOnlyOnceAcrossControllers() {
        val policy = PurgeableStartupPolicy()
        val values = mutableListOf<Boolean>()
        policy.configureOnce { values.add(it) }
        policy.enabled = false
        policy.configureOnce { values.add(it) }
        assertTrue(policy.enabled)
        assertEquals(listOf(true), values)
    }

    @Test
    fun disabledPolicySendsFalseOnlyOnceAcrossControllers() {
        val policy = PurgeableStartupPolicy()
        val values = mutableListOf<Boolean>()
        policy.enabled = false
        policy.configureOnce { values.add(it) }
        policy.enabled = true
        policy.configureOnce { values.add(it) }
        assertFalse(policy.enabled)
        assertEquals(listOf(false), values)
    }
}

private class NativePixels(
    var exclusive: Boolean = true,
    var unpinSucceeds: Boolean = true,
) {
    val calls = mutableListOf<String>()
    var pinSucceeds = true
    val usage =
        OhosPurgeableImageUsage(
            pin = {
                calls.add("pin")
                pinSucceeds
            },
            unpin = {
                calls.add("unpin")
                unpinSucceeds
            },
            hasExclusiveNativeReference = { exclusive },
        )
}

class OhosPurgeableDisplayTest {
    @Test
    fun onlyTheLastHiddenRootUnpinsAndOnlyTheFirstReturningRootPins() {
        val first = OhosImageDisplaySet()
        val second = OhosImageDisplaySet()
        val pixels = NativePixels()
        assertTrue(first.protect(pixels.usage))
        assertTrue(first.protect(pixels.usage))
        assertTrue(second.protect(pixels.usage))
        assertEquals(2, pixels.usage.displayRootCount)
        first.releaseUnused(emptySet())
        first.releaseUnused(emptySet())
        assertEquals(listOf("unpin", "pin"), pixels.calls)
        second.releaseUnused(emptySet())
        assertEquals(listOf("unpin", "pin", "unpin"), pixels.calls)
        assertTrue(first.protect(pixels.usage))
        assertTrue(second.protect(pixels.usage))
        assertEquals(listOf("unpin", "pin", "unpin", "pin"), pixels.calls)
        assertEquals(2, pixels.usage.displayRootCount)
        first.dispose()
        second.dispose()
        assertEquals(0, pixels.usage.displayRootCount)
    }

    @Test
    fun returningWithDifferentContentLeavesTheOldImageUnpinned() {
        val page = OhosImageDisplaySet()
        val old = NativePixels()
        val current = NativePixels()
        assertTrue(page.protect(old.usage))
        page.releaseUnused(emptySet())
        assertTrue(page.protect(current.usage))
        page.releaseUnused(setOf(current.usage))
        assertFalse(old.usage.pinned)
        assertEquals(listOf("unpin", "pin", "unpin"), old.calls)
        assertEquals(1, current.usage.displayRootCount)
        page.dispose()
    }

    @Test
    fun onlyImagesNeededForReplayStayProtected() {
        val page = OhosImageDisplaySet()
        val item = NativePixels()
        val other = NativePixels()
        page.protect(item.usage)
        page.protect(other.usage)
        page.releaseUnused(setOf(item.usage))
        assertEquals(listOf("unpin", "pin"), item.calls)
        assertEquals(1, item.usage.displayRootCount)
        assertFalse(other.usage.pinned)
        assertFalse(page.holds(other.usage))
        page.dispose()
        assertEquals(listOf("unpin", "pin", "unpin"), item.calls)
    }

    @Test
    fun failedPinDoesNotRegisterDisplayAndCanRetry() {
        val page = OhosImageDisplaySet()
        val pixels = NativePixels()
        pixels.pinSucceeds = false
        assertFalse(page.protect(pixels.usage))
        assertFalse(page.holds(pixels.usage))
        assertEquals(0, pixels.usage.displayRootCount)
        assertFalse(pixels.usage.pinned)
        pixels.pinSucceeds = true
        assertTrue(page.protect(pixels.usage))
        assertEquals(listOf("unpin", "pin", "pin"), pixels.calls)
        page.dispose()
    }

    @Test
    fun disposingAHiddenOwnerDoesNotReleaseAnotherOwnersUse() {
        val hidden = OhosImageDisplaySet()
        val visible = OhosImageDisplaySet()
        val pixels = NativePixels()
        hidden.protect(pixels.usage)
        visible.protect(pixels.usage)
        hidden.releaseUnused(emptySet())
        hidden.dispose()
        assertEquals(listOf("unpin", "pin"), pixels.calls)
        visible.releaseUnused(emptySet())
        assertEquals(listOf("unpin", "pin", "unpin"), pixels.calls)
    }

    @Test
    fun nestedImageDetectsReusableSlotBeforeDeactivation() {
        val slot = LayoutNode(isVirtual = true)
        val item = LayoutNode()
        val image = LayoutNode()
        slot.insertAt(0, item)
        item.insertAt(0, image)
        assertFalse(image.inReusableSlot())
        slot.isReusableSlot = true
        assertFalse(image.isDeactivated)
        assertTrue(image.inReusableSlot())
        slot.isReusableSlot = false
        assertFalse(image.inReusableSlot())
    }

    @Test
    fun closingInactivePageDoesNotUnpinOrDoublePinOnReturn() {
        val pixels = NativePixels()
        val first = OhosImageDisplaySet()
        val second = OhosImageDisplaySet()
        assertTrue(first.protect(pixels.usage))
        first.dispose(allowReclaim = false)
        assertEquals(0, pixels.usage.displayRootCount)
        assertTrue(second.protect(pixels.usage))
        assertEquals(listOf("unpin", "pin"), pixels.calls)
        second.dispose()
        assertEquals(listOf("unpin", "pin", "unpin"), pixels.calls)
    }
}

class OhosPurgeableImageUsageTest {
    @Test
    fun decodedPixelsCanBeReclaimedEvenIfNeverDrawn() {
        val pixels = NativePixels()
        assertEquals(listOf("unpin"), pixels.calls)
        assertFalse(pixels.usage.pinned)
        assertEquals(0, pixels.usage.displayRootCount)
    }

    @Test
    fun failedInitialUnpinKeepsProtectionAndRetriesAfterDisplay() {
        val pixels = NativePixels(unpinSucceeds = false)
        assertTrue(pixels.usage.pinned)
        assertTrue(pixels.usage.acquireDisplay())
        assertEquals(listOf("unpin"), pixels.calls)
        pixels.unpinSucceeds = true
        pixels.usage.releaseDisplay(allowReclaim = true)
        assertFalse(pixels.usage.pinned)
        assertEquals(listOf("unpin", "unpin"), pixels.calls)
    }

    @Test
    fun anotherNativeReferencePreventsUnpinAtDecodeAndAfterDisplay() {
        val pixels = NativePixels(exclusive = false)
        assertTrue(pixels.usage.acquireDisplay())
        pixels.usage.releaseDisplay(allowReclaim = true)
        assertTrue(pixels.calls.isEmpty())
        assertTrue(pixels.usage.pinned)
        pixels.exclusive = true
        assertTrue(pixels.usage.acquireDisplay())
        pixels.usage.releaseDisplay(allowReclaim = true)
        assertEquals(listOf("unpin"), pixels.calls)
    }

    @Test
    fun externalPixelUseAfterHideRestoresAndKeepsProtection() {
        val pixels = NativePixels()
        val usage = pixels.usage
        assertTrue(usage.acquireDisplay())
        usage.releaseDisplay(allowReclaim = true)
        assertTrue(usage.beforeExternalUse())
        assertTrue(usage.acquireDisplay())
        usage.releaseDisplay(allowReclaim = true)
        assertEquals(0, usage.displayRootCount)
        assertTrue(usage.pinned)
        assertEquals(listOf("unpin", "pin", "unpin", "pin"), pixels.calls)
    }

    @Test
    fun failedExternalPinDoesNotPreventLaterReclamation() {
        val pixels = NativePixels()
        pixels.pinSucceeds = false
        assertFalse(pixels.usage.beforeExternalUse())
        pixels.pinSucceeds = true
        assertTrue(pixels.usage.acquireDisplay())
        pixels.usage.releaseDisplay(allowReclaim = true)
        assertFalse(pixels.usage.pinned)
        assertEquals(listOf("unpin", "pin", "pin", "unpin"), pixels.calls)
    }
}

/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 */

package androidx.compose.ui.arkui.window

import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

class WindowManagerRegistryTest {
    private val registry = WindowManagerRegistry<Any>()

    @Test
    fun removingNewestRestoresSurvivingHost() {
        val a = Any()
        val b = Any()
        registry.update(a, "1", true, true)
        registry.update(b, "1", true, true)
        assertSame(b, registry.rotationManager())
        registry.remove(b)
        assertSame(a, registry.rotationManager())
        registry.remove(a)
        assertNull(registry.rotationManager())
        assertNull(registry.windowManager())
    }

    @Test
    fun hidingAndShowingChangesRoutingPriority() {
        val a = Any()
        val b = Any()
        registry.update(a, "1", true, true)
        registry.update(b, "1", true, true)
        registry.update(b, "1", false, true)
        assertSame(a, registry.rotationManager())
        assertSame(a, registry.windowManager())
        registry.update(b, "1", true, true)
        assertSame(b, registry.rotationManager())
        assertSame(b, registry.windowManager())
    }

    @Test
    fun participationChangesDoNotChangeWindowInformationPriority() {
        val a = Any()
        val b = Any()
        registry.update(a, "1", true, true)
        registry.update(b, "2", true, true)
        registry.update(a, "1", true, false)
        registry.update(a, "1", true, true)
        assertSame(a, registry.rotationManager())
        assertSame(b, registry.windowManager())
    }

    @Test
    fun optedOutHostKeepsWindowInformationButCannotReceiveRotation() {
        val a = Any()
        registry.update(a, "1", true, false)
        assertNull(registry.rotationManager())
        assertSame(a, registry.windowManager())
    }

    @Test
    fun hiddenHostCannotReceiveRotationEvenWhenParticipationChanges() {
        val a = Any()
        registry.update(a, "1", false, false)
        registry.update(a, "1", false, true)
        assertNull(registry.rotationManager())
        assertSame(a, registry.windowManager())
    }

    @Test
    fun duplicateRegistrationDoesNotStealOwnership() {
        val a = Any()
        val b = Any()
        registry.update(a, "1", true, true)
        registry.update(b, "1", true, true)
        registry.update(a, "1", true, true)
        assertSame(b, registry.rotationManager())
        assertSame(b, registry.windowManager())
    }

    @Test
    fun windowFilterNeverSelectsHostFromAnotherWindow() {
        val a = Any()
        val b = Any()
        registry.update(a, "1", true, true)
        registry.update(b, "2", true, true)
        assertSame(a, registry.rotationManager("1"))
        assertSame(b, registry.rotationManager("2"))
        assertNull(registry.rotationManager("3"))
        registry.update(a, "2", true, true)
        assertNull(registry.rotationManager("1"))
        assertSame(a, registry.rotationManager("2"))
    }

    @Test
    fun removalUsesIdentityAndIsIdempotent() {
        data class Host(val value: Int)
        val a = Host(1)
        val b = Host(1)
        registry.update(a, "1", true, true)
        registry.update(b, "1", true, true)
        registry.remove(a)
        registry.remove(a)
        assertSame(b, registry.rotationManager())
    }
}

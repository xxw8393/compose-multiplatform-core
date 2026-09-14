/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.test

import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.AnimationVector3D
import androidx.compose.animation.core.AnimationVector4D

/**
 * OHOS instrumented computation tests for pure [androidx.compose.animation.core] value APIs.
 */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
object AnimationCoreTestCases {

    fun registerAll() {
        ohosComputationTest("animationCore.animationVector_hashCode", "AnimationCoreTests") {
            assertEquals(AnimationVector1D(0f).hashCode(), AnimationVector(0f).hashCode(), "1D hash")
            assertEquals(AnimationVector2D(1f, 2f).hashCode(), AnimationVector(1f, 2f).hashCode(), "2D hash")
            assertEquals(AnimationVector3D(1f, 2f, 3f).hashCode(), AnimationVector(1f, 2f, 3f).hashCode(), "3D hash")
            assertEquals(AnimationVector4D(1f, 2f, 3f, 4f).hashCode(), AnimationVector(1f, 2f, 3f, 4f).hashCode(), "4D hash")

            assertNotEquals(AnimationVector1D(0f).hashCode(), AnimationVector(1f).hashCode(), "1D value hash")
            assertNotEquals(AnimationVector2D(2f, 1f).hashCode(), AnimationVector(1f, 2f).hashCode(), "2D order hash")
            assertNotEquals(
                AnimationVector3D(1f, 2f, 3f).hashCode(),
                AnimationVector(3f, 2f, 1f).hashCode(),
                "3D order hash",
            )
            assertNotEquals(
                AnimationVector4D(4f, 3f, 2f, 1f).hashCode(),
                AnimationVector(1f, 2f, 3f, 4f).hashCode(),
                "4D order hash",
            )
        }

        ohosComputationTest("animationCore.animationVector_factory", "AnimationCoreTests") {
            assertEquals(AnimationVector1D(200f), AnimationVector(200f), "1D factory")
            assertEquals(AnimationVector2D(7f, 500f), AnimationVector(7f, 500f), "2D factory")
            assertNotEquals(AnimationVector2D(7f, 501f), AnimationVector(7f, 500f), "2D factory differs")
            assertEquals(AnimationVector3D(35f, 26f, 50f), AnimationVector(35f, 26f, 50f), "3D factory")
            assertEquals(AnimationVector4D(1f, 2f, 3f, 4f), AnimationVector(1f, 2f, 3f, 4f), "4D factory")
        }
    }

    private fun <T> assertEquals(expected: T, actual: T, label: String) {
        if (expected != actual) throw AssertionError("$label: expected=$expected, actual=$actual")
    }

    private fun <T> assertNotEquals(unexpected: T, actual: T, label: String) {
        if (unexpected == actual) throw AssertionError("$label: unexpected=$unexpected, actual=$actual")
    }
}

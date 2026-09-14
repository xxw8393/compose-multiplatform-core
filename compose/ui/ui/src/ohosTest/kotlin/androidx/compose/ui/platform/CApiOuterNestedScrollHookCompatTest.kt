/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    androidx.compose.ui.annotation.InternalComposeApi::class,
)

package androidx.compose.ui.platform

import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.interop.arkc.ArkUI_NodeHandle
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Backward-compatibility contract for [CApiOuterNestedScrollHook].
 *
 * PR#223 changed the public `trackComposeItem` lambda from 1-arg `(ArkUI_NodeHandle)` to 2-arg
 * `(ArkUI_NodeHandle, ArkUIViewController)`, which is a source-incompatible break for downstream
 * CAPI callers. The fix restores the original 1-arg `trackComposeItem` and moves the multi-inner
 * capability to the additive [CApiOuterNestedScrollHook.trackComposeItemForInner]. This test locks
 * that contract in both dimensions:
 * - compile-time: [compileTimeBackwardCompatSurface] fails to compile if the 1-arg signature ever
 *   disappears again;
 * - runtime: [singleArgTrack_routesToSingleArgLambdaOnly] pins that the legacy 1-arg call reaches
 *   the single-inner path only, never the multi-inner one.
 */
class CApiOuterNestedScrollHookCompatTest {

    /**
     * Compile-only surface: the pre-PR#223 single-arg call MUST keep compiling alongside the new
     * multi-inner entry point. Not executed — its value is that this file fails to build if either
     * signature regresses.
     */
    @Suppress("unused")
    private fun compileTimeBackwardCompatSurface(
        hook: CApiOuterNestedScrollHook,
        handle: ArkUI_NodeHandle,
        controller: ArkUIViewController,
    ) {
        hook.trackComposeItem(handle) // original signature (single-inner)
        hook.trackComposeItemForInner(handle, controller) // new signature (multi-inner)
        hook.trackOuterItem(handle)
        hook.untrackItem(handle)
        hook.dispose()
    }

    /**
     * Legacy 1-arg `trackComposeItem(handle)` must route to the single-inner lambda only, leaving
     * the multi-inner path untouched. Uses recording lambdas (no native registration), so it runs
     * as a plain host-independent unit check of the hook's dispatch contract.
     */
    @Test
    fun singleArgTrack_routesToSingleArgLambdaOnly() {
        var singleArgCalls = 0
        var multiArgCalls = 0
        val hook =
            CApiOuterNestedScrollHook(
                trackComposeItem = { _ -> singleArgCalls++ },
                trackComposeItemForInner = { _, _ -> multiArgCalls++ },
                trackOuterItem = {},
                untrackItem = {},
                dispose = {},
            )

        // ArkUI_NodeHandle is a nullable CPointer; null is a valid value for this dispatch check.
        hook.trackComposeItem(null)

        assertEquals(
            1,
            singleArgCalls,
            "legacy single-arg call must invoke the single-inner lambda",
        )
        assertEquals(
            0,
            multiArgCalls,
            "legacy single-arg call must not touch the multi-inner lambda",
        )
    }
}

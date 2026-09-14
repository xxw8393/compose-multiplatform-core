/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.arkui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity

/**
 * **C→A same-axis nested scroll (outer Compose + inner ArkTS), fusion-only.**
 *
 * Mirror of A→C (outer ArkUI List drives inner Compose): here the **outer Compose LazyColumn is the
 * single driver** — it owns the drag + fling gesture, and on every scroll frame (drag and Compose
 * fling, via [NestedScrollConnection.onPreScroll]) it drives the inner ArkTS scroller first, then
 * scrolls itself with the remainder. The inner ArkTS List sets `enableScrollInteraction(false)` so
 * it neither self-scrolls nor edge-damps (the ArkUI edge-damping is exactly what broke the old
 * onScrollFrameBegin-based handoff).
 *
 * Fling is free, exactly as in A→C: Compose's own fling engine emits per-frame onPreScroll
 * (source=Fling), so the same per-frame inner-drive carries the inner along.
 */

/**
 * Which inner ArkTS interop is currently under the finger. Set by the C→A-driver pointer-interop
 * filter ([pointerInteropFilterC2ADriver]) on touch-down, cleared on up/cancel. The outer
 * connection's onPreScroll reads it so a multi-inner outer (e.g. S15's 10 groups) drives the right
 * one; null when the gesture is on an outer-only area → outer scrolls normally.
 *
 * [drive] takes a delta in vp (positive = content forward / finger up) and returns the amount the
 * inner consumed (vp); the remainder is left to the outer LazyColumn.
 */
internal object C2AActiveInner {
    /** Identity of the inner interop view that owns the current [drive] (for safe disposal clearing). */
    var owner: Any? = null
        private set
    var drive: ((Float) -> Float)? = null
        private set

    /**
     * Bumped on every [set] (i.e. every new touch-down on an inner). Lets the outer connection
     * detect that a newer gesture has registered a (possibly different) inner, so a still-decaying
     * previous fling stops driving it — see [rememberFusionC2AOuterNestedScrollConnection].
     */
    var epoch: Int = 0
        private set

    fun set(owner: Any, drive: (Float) -> Float) {
        this.owner = owner
        this.drive = drive
        epoch++
    }

    /**
     * Clear only if [owner] still owns it. Called when the inner interop view is disposed/recycled
     * (e.g. an outer LazyColumn recycles it mid-fling) — without this, a lingering [drive] would call
     * napi_get_reference_value on the freed view ref and SIGSEGV during the fling's async frames.
     */
    fun clearIf(owner: Any) {
        if (this.owner === owner) {
            this.owner = null
            this.drive = null
        }
    }
}

/**
 * Fusion impl of the outer-LazyColumn nested-scroll connection. Routed from the common
 * `rememberC2AOuterNestedScrollConnection()` via the NestedScrollSupport strategy (skia → no-op).
 */
@Composable
fun rememberFusionC2AOuterNestedScrollConnection(): NestedScrollConnection {
    val density = LocalDensity.current.density
    return remember(density) {
        object : NestedScrollConnection {
            // Owner snapshotted when THIS gesture's fling begins, so onPostFling clears only the inner
            // this fling drove — not a newer inner already registered by a subsequent gesture. (A slow
            // fling's late onPostFling must not wipe the next gesture's active → "inner doesn't move,
            // outer does" on consecutive flings.)
            private var flingOwner: Any? = null
            // Epoch of the active inner when THIS gesture's fling began. Consecutive cross-inner fling:
            // after a new gesture's touch-down registers another inner (epoch bumped), the previous
            // fling's still-arriving frames would otherwise drive the freshly-registered inner with the
            // old inner's momentum (~130ms residual). Guarding fling frames on epoch match stops that.
            private var flingEpoch: Int = -1

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val drive = C2AActiveInner.drive ?: return Offset.Zero
                if (available.y == 0f) return Offset.Zero
                // Stale-fling guard: a fling (SideEffect) frame may only drive while no newer gesture
                // has registered an inner since this fling started. Drag (UserInput) frames belong to
                // the current gesture and always drive.
                if (source == NestedScrollSource.SideEffect && C2AActiveInner.epoch != flingEpoch) {
                    return Offset.Zero
                }
                val consumedVp = drive(available.y / density)
                return Offset(0f, consumedVp * density)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                flingOwner = C2AActiveInner.owner
                flingEpoch = C2AActiveInner.epoch
                return Velocity.Zero
            }

            // Gesture (drag + its fling) ended: drop the active inner THIS gesture drove, so the next
            // gesture on an outer-only area scrolls the outer. Guard on epoch: if a newer touch-down
            // re-registered an inner since this fling began (epoch advanced) this stale fling's late
            // onPostFling must NOT clear it (consecutive cross-inner fling — the inner now belongs to
            // the new gesture).
            //
            // KNOWN LIMITATION: if the outer is in a Cupertino overscroll-bounce settle when the user
            // re-grabs the SAME inner to drag the other way, that re-touch's ACTION_DOWN is fully
            // captured by the outer's fling-catch (the inner interop receives no touch events, epoch
            // does NOT advance), so this clear still fires and the inner's drag finds drive=null →
            // inner doesn't move, outer releases. Narrow edge (overscroll + immediate reverse drag on
            // the same inner). Fixing it needs the inner to register via an earlier Initial-pass
            // pointer observer that bypasses the outer-captured PointerInteropFilter — deferred.
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (C2AActiveInner.epoch == flingEpoch) {
                    flingOwner?.let { C2AActiveInner.clearIf(it) }
                }
                flingOwner = null
                return Velocity.Zero
            }
        }
    }
}

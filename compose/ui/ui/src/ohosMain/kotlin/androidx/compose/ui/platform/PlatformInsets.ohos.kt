/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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
    androidx.compose.runtime.ExperimentalComposeApi::class,
    androidx.compose.runtime.InternalComposeApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.ui.InternalComposeUiApi::class
)
package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.napi.asBoolean
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.JsFunction
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.napi.asDouble
import androidx.compose.ui.napi.asInt
import androidx.compose.ui.napi.asJsObject
import androidx.compose.ui.napi.jsFunction
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toCValues
import kotlinx.cinterop.value
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_call_function
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_ok
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_valueVar
import androidx.compose.ui.platform.AvoidAreaType.*
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.ComposeArkUIViewContainer
import androidx.compose.ui.window.WindowDecorApiSupport
import androidx.compose.ui.window.clearNapiException
import androidx.compose.ui.window.queryWindowDecorHeightOrNull
import androidx.compose.ui.window.queryTitleButtonRectOrNull
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope

/**
 * Composition local for SafeArea of ComposeUIViewController
 *
 * Provides safe area insets (status bar + navigation bar) for the current window.
 * The value is derived from LocalPlatformInsetsHolder in ComposeArkUIViewContainer.
 */
@InternalComposeApi
val LocalSafeArea: ProvidableCompositionLocal<PlatformInsets> = compositionLocalOf {
    PlatformInsets.Zero
}

/**
 * Composition local for layoutMargins of ComposeUIViewController.
 *
 * On HarmonyOS, layout margins are always Zero as the platform does not have
 * a layout margins concept. This CompositionLocal is retained for API consistency
 * with the UIKit platform and for use by SafeAreaInsetsConfig.excludeInsets.
 */
@InternalComposeApi
val LocalLayoutMargins: ProvidableCompositionLocal<PlatformInsets> = staticCompositionLocalOf {
    PlatformInsets.Zero
}

@InternalComposeApi
val LocalPlatformInsetsHolder = staticCompositionLocalOf<PlatformInsetsHolder> {
    error("No PlatformInsetsHolder provided")
}

/**
 * OHOS-side switch between the reviewed top-only behavior and the smart coverage rules.
 * - Default (`false`): displayCutout keeps only its top contribution (the reviewed revert
 *   behavior — sides/bottom are zeroed regardless of coverage).
 * - Opt-in (`true`): a cutout rect fully contained by a single system avoidance rect no
 *   longer contributes its side inset, while partially exposed or separated cutouts keep
 *   their avoidance.
 * The change takes effect on the next composition.
 */
@InternalComposeApi
object OhosCutoutSideAvoidance {
    var enabled: Boolean by mutableStateOf(false)
}

/** Dynamic Compose 1.12 window-insets view over the OHOS avoid-area holder. */
@OptIn(InternalComposeUiApi::class)
internal class OhosPlatformWindowInsets(
    private val holder: PlatformInsetsHolder,
    private val safeInsetsExcluded: Boolean = false,
    private val imeExcluded: Boolean = false,
    private val contentOffset: IntOffset = IntOffset.Zero,
    private val contentSize: IntSize = IntSize.Zero,
    private val isSplitPaneRoot: Boolean = false,
) : PlatformWindowInsets {
    private fun dynamic(values: () -> PlatformInsetsValues): PlatformInsets = PlatformInsets(
        getLeft = { values().left },
        getTop = { values().top },
        getRight = { values().right },
        getBottom = { values().bottom },
    )

    private val zeroIfSafeExcluded: (PlatformInsetsValues) -> PlatformInsetsValues = {
        if (safeInsetsExcluded) PlatformInsetsValues.Zero else it
    }

    private val decorManager
        get() = (holder.owner as? ComposeArkUIViewContainer)?.windowDecorManager

    private val isImmersiveLayout: Boolean
        get() = decorManager?.isImmersiveLayout ?: false

    private fun immersiveAware(values: PlatformInsetsValues): PlatformInsetsValues =
        if (isImmersiveLayout) values else PlatformInsetsValues.Zero

    private fun resolvedDisplayCutout(): PlatformInsetsValues {
        val containerSize = holder.containerSize
        val cutoutInsets =
            when {
                contentSize.width > 0 && contentSize.height > 0 ->
                    holder.displayCutoutArea.toPaneInsets(
                        contentOffset,
                        contentSize,
                        containerSize,
                        holder.statusBars,
                        holder.navigationBars,
                        isImmersiveLayout,
                    )
                isSplitPaneRoot && containerSize.width > 0 && containerSize.height > 0 ->
                    holder.displayCutoutArea.toSplitPaneRootInsets(
                        containerSize,
                        holder.statusBars,
                        holder.navigationBars,
                        isImmersiveLayout,
                    )
                containerSize.width > 0 && containerSize.height > 0 ->
                    holder.displayCutoutArea.toPaneInsets(
                        IntOffset.Zero,
                        containerSize,
                        containerSize,
                        holder.statusBars,
                        holder.navigationBars,
                        isImmersiveLayout,
                    )
                else -> holder.displayCutout
            }
        val afterExclusions = cutoutInsets
            .excludeTopCoveredByStatusBar(holder.statusBars, isImmersiveLayout)
            .excludeBottomCoveredByNavigationBar(holder.navigationBars, isImmersiveLayout)
        val paneTop =
            if (contentSize.width > 0 && contentSize.height > 0) contentOffset.y else 0
        val paneBottom =
            if (contentSize.width > 0 && contentSize.height > 0) {
                contentOffset.y + contentSize.height
            } else {
                containerSize.height
            }
        val hasContainer = containerSize.width > 0 && containerSize.height > 0
        return if (OhosCutoutSideAvoidance.enabled && isImmersiveLayout && hasContainer) {
            afterExclusions.applyCutoutCoverageRules(
                cutoutArea = holder.displayCutoutArea,
                statusBarRect = holder.statusBarArea.topRect,
                bottomBarRect = holder.navigationBarArea.bottomRect,
                keyboardRect = holder.keyboardArea.bottomRect,
                sideCoverRects = listOfNotNull(
                    holder.systemGestureArea.leftRect.takeIf { it.width > 0 && it.height > 0 },
                    holder.systemGestureArea.rightRect.takeIf { it.width > 0 && it.height > 0 },
                ),
                paneTop = paneTop,
                paneBottom = paneBottom,
            )
        } else {
            // Revert behavior: top-only projection, unconditional (matches d68ee64d959)
            PlatformInsetsValues(0, afterExclusions.top, 0, 0)
        }
    }

    override val captionBar: PlatformInsets = dynamic {
        val values =
            if (decorManager?.isDecorVisible != false || holder.windowTitleButton.top == 0) {
                PlatformInsetsValues.Zero
            } else {
                PlatformInsetsValues(0, holder.windowDecor.top, 0, 0)
            }
        zeroIfSafeExcluded(values)
    }
    override val displayCutout: PlatformInsets = dynamic {
        zeroIfSafeExcluded(resolvedDisplayCutout())
    }
    override val ime: PlatformInsets = dynamic {
        if (imeExcluded) PlatformInsetsValues.Zero else holder.ime
    }
    override val mandatorySystemGestures: PlatformInsets = dynamic {
        PlatformInsetsValues.Zero
    }
    override val navigationBars: PlatformInsets = dynamic {
        zeroIfSafeExcluded(immersiveAware(holder.navigationBars))
    }
    override val statusBars: PlatformInsets = dynamic {
        zeroIfSafeExcluded(immersiveAware(holder.statusBars))
    }
    override val systemBars: PlatformInsets = PlatformInsets(
        getLeft = { maxOf(statusBars.left, navigationBars.left, captionBar.left) },
        getTop = { maxOf(statusBars.top, navigationBars.top, captionBar.top) },
        getRight = { maxOf(statusBars.right, navigationBars.right, captionBar.right) },
        getBottom = { maxOf(statusBars.bottom, navigationBars.bottom, captionBar.bottom) },
    )
    override val systemGestures: PlatformInsets = dynamic {
        zeroIfSafeExcluded(immersiveAware(holder.systemGestures))
    }
    override val tappableElement: PlatformInsets
        get() = navigationBars

    override fun forContentBounds(
        offset: IntOffset,
        size: IntSize,
        isSplitPaneRoot: Boolean,
    ): PlatformWindowInsets =
        OhosPlatformWindowInsets(
            holder = holder,
            safeInsetsExcluded = safeInsetsExcluded,
            imeExcluded = imeExcluded,
            contentOffset = offset,
            contentSize = size,
            isSplitPaneRoot = isSplitPaneRoot,
        )

    override fun excluding(safeInsets: Boolean, ime: Boolean): PlatformWindowInsets {
        if (!safeInsets && !ime) return this
        return OhosPlatformWindowInsets(
            holder = holder,
            safeInsetsExcluded = safeInsetsExcluded || safeInsets,
            imeExcluded = imeExcluded || ime,
            contentOffset = contentOffset,
            contentSize = contentSize,
            isSplitPaneRoot = isSplitPaneRoot,
        )
    }
}

private fun PlatformAvoidArea.toPaneInsets(
    paneOffset: IntOffset,
    paneSize: IntSize,
    containerSize: IntSize,
    statusBars: PlatformInsetsValues,
    navigationBars: PlatformInsetsValues,
    isImmersiveLayout: Boolean,
): PlatformInsetsValues {
    val paneBounds = EffectivePaneBounds.from(paneOffset, paneSize, containerSize)
        ?: return PlatformInsetsValues.Zero
    val top = topRect.intersect(paneBounds)?.let { it.bottom - paneBounds.top } ?: 0
    val left = leftRect.intersect(paneBounds)?.let { it.right - paneBounds.left } ?: 0
    val right =
        rightRect.toNonImmersiveRightInset(
            paneBounds,
            containerSize,
            statusBars,
            navigationBars,
            isImmersiveLayout,
        ) ?: rightRect.intersect(paneBounds)?.let { paneBounds.right - it.left } ?: 0
    val bottom =
        bottomRect.toNonImmersiveBottomInset(
            paneBounds,
            containerSize,
            statusBars,
            navigationBars,
            isImmersiveLayout,
        ) ?: bottomRect.intersect(paneBounds)?.let { paneBounds.bottom - it.top } ?: 0
    return PlatformInsetsValues(left, top, right, bottom)
}

private fun PlatformAvoidArea.toSplitPaneRootInsets(
    containerSize: IntSize,
    statusBars: PlatformInsetsValues,
    navigationBars: PlatformInsetsValues,
    isImmersiveLayout: Boolean,
): PlatformInsetsValues {
    val paneBounds = EffectivePaneBounds.from(IntOffset.Zero, containerSize, containerSize)
        ?: return PlatformInsetsValues.Zero
    val top = topRect.intersect(paneBounds)?.let { it.bottom - paneBounds.top } ?: 0
    val bottom =
        bottomRect.toNonImmersiveBottomInset(
            paneBounds,
            containerSize,
            statusBars,
            navigationBars,
            isImmersiveLayout,
        ) ?: bottomRect.intersect(paneBounds)?.let { paneBounds.bottom - it.top } ?: 0
    return PlatformInsetsValues(left = 0, top = top, right = 0, bottom = bottom)
}

private fun PlatformInsetsValues.excludeTopCoveredByStatusBar(
    statusBars: PlatformInsetsValues,
    isImmersiveLayout: Boolean,
): PlatformInsetsValues {
    val adjustedTop =
        if (!isImmersiveLayout && top > 0 && statusBars.top > 0) {
            (top - statusBars.top).coerceAtLeast(0)
        } else {
            top
        }
    return if (adjustedTop == top) this else PlatformInsetsValues(left, adjustedTop, right, bottom)
}

private fun PlatformInsetsValues.excludeBottomCoveredByNavigationBar(
    navigationBars: PlatformInsetsValues,
    isImmersiveLayout: Boolean,
): PlatformInsetsValues {
    val adjustedBottom =
        if (!isImmersiveLayout && bottom > 0 && navigationBars.bottom > 0) {
            (bottom - navigationBars.bottom).coerceAtLeast(0)
        } else {
            bottom
        }
    return if (adjustedBottom == bottom) this
    else PlatformInsetsValues(left, top, right, adjustedBottom)
}

/**
 * Cutout coverage rules: a cutout rect fully contained by a single system avoidance
 * rect no longer contributes its side inset (the covering bar already keeps content
 * away from that region). A top-bar cover redirects the requirement to the top edge
 * using the cutout's bottom edge, a bottom-bar cover to the bottom edge using the
 * cutout's top edge, so per-side max merging in safeDrawing absorbs it. Horizontal
 * covers win over side covers; partial overlap or separation keeps the side
 * avoidance (two rects each covering a part do not count as covered).
 */
internal fun PlatformInsetsValues.applyCutoutCoverageRules(
    cutoutArea: PlatformAvoidArea,
    statusBarRect: PlatformAvoidRect,
    bottomBarRect: PlatformAvoidRect,
    keyboardRect: PlatformAvoidRect,
    sideCoverRects: List<PlatformAvoidRect>,
    paneTop: Int,
    paneBottom: Int,
): PlatformInsetsValues {
    var left = left
    var top = top
    var right = right
    var bottom = bottom

    fun fullyCovers(cover: PlatformAvoidRect, hole: PlatformAvoidRect): Boolean =
        cover.width > 0 && cover.height > 0 &&
            hole.width > 0 && hole.height > 0 &&
            cover.left <= hole.left && hole.right <= cover.right &&
            cover.top <= hole.top && hole.bottom <= cover.bottom

    fun adjustSideHole(rect: PlatformAvoidRect, zeroSide: () -> Unit) {
        if (rect.width <= 0 || rect.height <= 0) return
        when {
            fullyCovers(statusBarRect, rect) -> {
                zeroSide()
                if (rect.bottom > paneTop) top = maxOf(top, rect.bottom - paneTop)
            }
            fullyCovers(bottomBarRect, rect) || fullyCovers(keyboardRect, rect) -> {
                zeroSide()
                if (rect.top < paneBottom) bottom = maxOf(bottom, paneBottom - rect.top)
            }
            sideCoverRects.any { fullyCovers(it, rect) } -> zeroSide()
        }
    }
    adjustSideHole(cutoutArea.leftRect) { left = 0 }
    adjustSideHole(cutoutArea.rightRect) { right = 0 }
    return PlatformInsetsValues(left, top, right, bottom)
}

private fun PlatformAvoidRect.toNonImmersiveRightInset(
    paneBounds: EffectivePaneBounds,
    containerSize: IntSize,
    statusBars: PlatformInsetsValues,
    navigationBars: PlatformInsetsValues,
    isImmersiveLayout: Boolean,
): Int? {
    if (isImmersiveLayout || width <= 0 || height <= 0) return null
    val verticalReferenceTop = (paneBounds.top - statusBars.top.coerceAtLeast(0)).coerceAtLeast(0)
    val verticalReferenceBottom = paneBounds.bottom + navigationBars.bottom.coerceAtLeast(0)
    if (maxOf(top, verticalReferenceTop) >= minOf(bottom, verticalReferenceBottom)) return 0
    val containerRight = containerSize.width.takeIf { it > 0 } ?: paneBounds.right
    val visibleRightBar = navigationBars.right.coerceAtLeast(0)
    val isRightEdgePane = paneBounds.right >= (containerRight - visibleRightBar).coerceAtLeast(0)
    val overlapsPaneHorizontally = maxOf(left, paneBounds.left) < minOf(right, paneBounds.right)
    if (!isRightEdgePane && !overlapsPaneHorizontally) return 0
    val physicalRight =
        if (right <= containerRight) containerRight
        else (containerRight + visibleRightBar).coerceAtLeast(right)
    if (left >= physicalRight || (!isRightEdgePane && left >= paneBounds.right)) return 0
    val effectivePaneRight = if (isRightEdgePane) physicalRight else paneBounds.right
    return (effectivePaneRight - left).coerceAtLeast(0)
}

private fun PlatformAvoidRect.toNonImmersiveBottomInset(
    paneBounds: EffectivePaneBounds,
    containerSize: IntSize,
    statusBars: PlatformInsetsValues,
    navigationBars: PlatformInsetsValues,
    isImmersiveLayout: Boolean,
): Int? {
    if (isImmersiveLayout || width <= 0 || height <= 0) return null
    if (maxOf(left, paneBounds.left) >= minOf(right, paneBounds.right)) return 0
    val containerBottom = containerSize.height.takeIf { it > 0 } ?: paneBounds.bottom
    val physicalBottom =
        if (bottom <= containerBottom) containerBottom
        else {
            val visibleBarsHeight =
                statusBars.top.coerceAtLeast(0) + navigationBars.bottom.coerceAtLeast(0)
            (containerBottom + visibleBarsHeight).coerceAtLeast(bottom)
        }
    if (top >= physicalBottom) return 0
    return (physicalBottom - top).coerceAtLeast(0)
}

private fun PlatformAvoidRect.intersect(paneBounds: EffectivePaneBounds): IntersectRect? {
    if (width <= 0 || height <= 0) return null
    val intersectionLeft = maxOf(left, paneBounds.left)
    val intersectionTop = maxOf(top, paneBounds.top)
    val intersectionRight = minOf(right, paneBounds.right)
    val intersectionBottom = minOf(bottom, paneBounds.bottom)
    if (intersectionLeft >= intersectionRight || intersectionTop >= intersectionBottom) return null
    return IntersectRect(intersectionLeft, intersectionTop, intersectionRight, intersectionBottom)
}

private data class EffectivePaneBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    companion object {
        fun from(
            paneOffset: IntOffset,
            paneSize: IntSize,
            containerSize: IntSize,
        ): EffectivePaneBounds? {
            if (paneSize.width <= 0 || paneSize.height <= 0) return null
            val rawRight = paneOffset.x + paneSize.width
            val rawBottom = paneOffset.y + paneSize.height
            val left = maxOf(paneOffset.x, 0)
            val top = maxOf(paneOffset.y, 0)
            val right = minOf(rawRight, containerSize.width.takeIf { it > 0 } ?: rawRight)
            val bottom = minOf(rawBottom, containerSize.height.takeIf { it > 0 } ?: rawBottom)
            if (left >= right || top >= bottom) return null
            return EffectivePaneBounds(left, top, right, bottom)
        }
    }
}

private data class IntersectRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

@InternalComposeApi
class PlatformInsetsHolder internal constructor(internal val owner: ArkUIViewController) {

    val containerSize: IntSize
        get() = currentContainerSize()

    var statusBarArea by mutableStateOf(initAvoidAreaValue(owner.context, TYPE_SYSTEM))
        private set
    val statusBars: PlatformInsetsValues
        get() = platformInsets(TYPE_SYSTEM, statusBarArea, containerSize.width, containerSize.height)

    var navigationBarArea by mutableStateOf(initAvoidAreaValue(owner.context, TYPE_NAVIGATION_INDICATOR))
        private set
    val navigationBars: PlatformInsetsValues
        get() = platformInsets(TYPE_NAVIGATION_INDICATOR, navigationBarArea, containerSize.width, containerSize.height)

    var displayCutoutArea by mutableStateOf(initAvoidAreaValue(owner.context, TYPE_CUTOUT))
        private set
    val displayCutout: PlatformInsetsValues
        get() = platformInsets(TYPE_CUTOUT, displayCutoutArea, containerSize.width, containerSize.height)

    var keyboardArea by mutableStateOf(initAvoidAreaValue(owner.context, TYPE_KEYBOARD))
        private set
    private val keyboardAnimation = OhosImeInsetsAnimation(
        initialHeightPx = keyboardArea.bottomRect.height.toFloat(),
        coroutineScope = CoroutineScope(MainDispatcherFactory.getDispatcher()),
    )
    internal val keyboardOverlapHeightPx: Float
        get() = keyboardAnimation.heightPx
    val ime: PlatformInsetsValues
        get() = platformInsets(TYPE_KEYBOARD, keyboardArea, containerSize.width, containerSize.height)

    var systemGestureArea by mutableStateOf(initAvoidAreaValue(owner.context, TYPE_SYSTEM_GESTURE))
        private set
    val systemGestures: PlatformInsetsValues
        get() = platformInsets(TYPE_SYSTEM_GESTURE, systemGestureArea, containerSize.width, containerSize.height)

    var windowDecor by mutableStateOf(initWindowDecorInsets(owner.context))
    var windowTitleButton by mutableStateOf(initWindowTitleButtonInsets(owner.context))

    private var callback: JsFunction<PlatformInsetsHolder, Unit>? = null
    private var titleButtonRectCallback: JsFunction<PlatformInsetsHolder, Unit>? = null

    init {
        owner.lifecycle.addObserver(
            object : DefaultLifecycleObserver{
                override fun onCreate(owner: LifecycleOwner) {
                    registerMessengerListeners()
                    if (owner is ArkUIViewController) {
                        bindListener(owner.context)
                        bindTitleButtonRectListener(owner.context)
                    }
                }

                override fun onResume(owner: LifecycleOwner) {
                    refreshCurrentWindowInsets()
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    keyboardAnimation.dispose()
                    if (owner is ArkUIViewController) {
                        unbindListener(owner.context)
                        unbindTitleButtonRectListener(owner.context)
                    }
                }
            }
        )
    }

    /** One bounded snapshot on foreground entry or first window readiness, never per area change. */
    internal fun refreshCurrentWindowInsets() {
        val context = owner.context
        fun refresh(label: String, update: () -> Unit) {
            try {
                update()
            } catch (e: Throwable) {
                kLog.w("PlatformInsetsHolder: $label refresh failed: ${e.message}")
            }
        }
        refresh("system") { statusBarArea = initAvoidAreaValue(context, TYPE_SYSTEM) }
        refresh("navigation") {
            navigationBarArea = initAvoidAreaValue(context, TYPE_NAVIGATION_INDICATOR)
        }
        refresh("cutout") { displayCutoutArea = initAvoidAreaValue(context, TYPE_CUTOUT) }
        refresh("keyboard") {
            keyboardArea = initAvoidAreaValue(context, TYPE_KEYBOARD)
            keyboardAnimation.animateTo(
                keyboardArea.bottomRect.height.toFloat(),
                animate = isFusionRenderer(),
            )
        }
        refresh("gesture") { systemGestureArea = initAvoidAreaValue(context, TYPE_SYSTEM_GESTURE) }
        refreshWindowChrome()
    }

    private fun registerMessengerListeners() {
        val internalOwner = owner as? InternalArkUIViewController
        if (internalOwner == null) {
            kLog.e("PlatformInsetsHolder: owner is not InternalArkUIViewController, cannot register messenger listeners")
            return
        }

        internalOwner.messenger.onReceive("compose.ui:WindowInsets.imeAnimation") { message ->
            try {
                val parameters = JsEnv.getGlobal().asJsObject()["JSON"].asJsObject()
                    .call("parse", JsEnv.createStringUtf8(message)).asJsObject()
                val showing = parameters["showing"].asBoolean() ?: return@onReceive ""
                val animated = parameters["animated"].asBoolean() ?: return@onReceive ""
                val spec = if (animated) {
                    val curve = parameters["curve"].asInt() ?: return@onReceive ""
                    val duration = parameters["duration"].asDouble() ?: return@onReceive ""
                    val params = parameters["params"].asJsObject()
                    val count = params["length"].asInt() ?: return@onReceive ""
                    if (count != 0 && count != 4) return@onReceive ""
                    val values = DoubleArray(count)
                    for (index in values.indices) {
                        values[index] = JsEnv.getElement(params.jsValue, index).asDouble()
                            ?: return@onReceive ""
                    }
                    createOhosImeAnimationSpec(curve, duration, values)
                } else {
                    createOhosImeAnimationSpec(0, 0.0, doubleArrayOf())
                }
                if (spec != null) {
                    keyboardAnimation.prepareSystemAnimation(showing, spec)
                }
            } catch (e: Throwable) {
                clearNapiException()
                kLog.w("PlatformInsetsHolder: invalid keyboard animation: ${e.message}")
            }
            ""
        }
    }

    private fun bindListener(context: Context) {

        if (callback != null) {
            unbindListener(context)
        }

        val callback = jsFunction(this) { data: JsObject? ->

            data ?: return@jsFunction

            val typeValue = data["type"].asInt() ?: return@jsFunction
            val type = avoidAreaTypeOrNull(typeValue)
                ?: run {
                    reportUnknownAvoidAreaType(typeValue)
                    return@jsFunction
                }

            val area = platformAvoidArea(data["area"].asJsObject())
            when (type) {
                TYPE_SYSTEM -> statusBarArea = area
                TYPE_CUTOUT -> displayCutoutArea = area
                TYPE_SYSTEM_GESTURE -> systemGestureArea = area
                TYPE_KEYBOARD -> {
                    keyboardArea = area
                    keyboardAnimation.animateTo(
                        area.bottomRect.height.toFloat(),
                        animate = isFusionRenderer(),
                    )
                }
                TYPE_NAVIGATION_INDICATOR -> navigationBarArea = area
            }
            (owner as? ComposeArkUIViewContainer)?.windowDecorManager?.refreshImmersiveLayout()
        }

        context.rawValue.asJsObject()
            .get("windowStage").asJsObject()
            .call("getMainWindowSync").asJsObject()
            .call("on", JsEnv.createStringUtf8("avoidAreaChange"), callback.jsValue)

        this.callback = callback
    }

    private fun unbindListener(context: Context) {

        val callback = callback ?: return

        context.rawValue.asJsObject()
            .get("windowStage").asJsObject()
            .call("getMainWindowSync").asJsObject()
            .call("off", JsEnv.createStringUtf8("avoidAreaChange"), callback.jsValue)

        callback.dispose()
        this.callback = null
    }

    private fun currentContainerSize(): IntSize =
        (owner as? ComposeArkUIViewContainer)?.windowContext?.windowInfo?.containerSize ?: IntSize.Zero

    private fun initAvoidAreaValue(context: Context, type: AvoidAreaType): PlatformAvoidArea {
        val avoidArea = context.rawValue.asJsObject()
            .get("windowStage").asJsObject()
            .call("getMainWindowSync").asJsObject()
            .call("getWindowAvoidArea", JsEnv.createInt32(type.platformValue)).asJsObject()
        return platformAvoidArea(avoidArea)
    }

    private fun platformAvoidArea(area: JsObject): PlatformAvoidArea =
        PlatformAvoidArea(
            visible = area["visible"].asBoolean() ?: false,
            topRect = platformAvoidRect(area["topRect"].asJsObject()),
            leftRect = platformAvoidRect(area["leftRect"].asJsObject()),
            rightRect = platformAvoidRect(area["rightRect"].asJsObject()),
            bottomRect = platformAvoidRect(area["bottomRect"].asJsObject())
        )

    private fun platformAvoidRect(rect: JsObject): PlatformAvoidRect =
        PlatformAvoidRect(
            left = rect["left"].asInt() ?: 0,
            top = rect["top"].asInt() ?: 0,
            width = rect["width"].asInt() ?: 0,
            height = rect["height"].asInt() ?: 0
        )

    private fun platformInsets(
        type: AvoidAreaType,
        area: PlatformAvoidArea,
        containerWidth: Int,
        containerHeight: Int
    ): PlatformInsetsValues =
        PlatformInsetsValues(
            left = insetOrZero(area.leftRect.width) { area.leftRect.right },
            top = insetOrZero(area.topRect.height) { area.topRect.bottom },
            right = insetOrZero(area.rightRect.width) { containerWidth - area.rightRect.left },
            bottom = bottomInset(type, area.bottomRect, containerHeight)
        )

    private inline fun insetOrZero(size: Int, value: () -> Int): Int =
        if (size > 0) value().coerceAtLeast(0) else 0

    private fun bottomInset(
        type: AvoidAreaType,
        rect: PlatformAvoidRect,
        containerHeight: Int
    ): Int =
        if (type == TYPE_KEYBOARD) {
            // Use the animated height even after the target keyboard rectangle becomes empty.
            (keyboardOverlapHeightPx.roundToInt() - keyboardNavigationBottomInset()).coerceAtLeast(0)
        } else {
            insetOrZero(rect.height) {
                if (type == TYPE_NAVIGATION_INDICATOR) rect.height else containerHeight - rect.top
            }
        }

    private fun keyboardNavigationBottomInset(): Int {
        val isImmersiveLayout =
            (owner as? ComposeArkUIViewContainer)?.windowDecorManager?.isImmersiveLayout ?: false
        return if (isImmersiveLayout) 0 else navigationBars.bottom
    }

    private fun avoidAreaTypeOrNull(typeValue: Int): AvoidAreaType? =
        when (typeValue) {
            TYPE_SYSTEM.platformValue -> TYPE_SYSTEM
            TYPE_CUTOUT.platformValue -> TYPE_CUTOUT
            TYPE_SYSTEM_GESTURE.platformValue -> TYPE_SYSTEM_GESTURE
            TYPE_KEYBOARD.platformValue -> TYPE_KEYBOARD
            TYPE_NAVIGATION_INDICATOR.platformValue -> TYPE_NAVIGATION_INDICATOR
            else -> null
        }

    private fun reportUnknownAvoidAreaType(typeValue: Int) {
        kLog.e(
            "PlatformInsetsHolder: unsupported avoidAreaChange type=$typeValue, " +
                "supported=${AvoidAreaType.entries.joinToString { "${it.name}=${it.platformValue}" }}. " +
                "Ignoring this event to keep the application running."
        )
    }

    /**
     * Enable listening for changes in the rectangular area of minimize, maximize, and close buttons on the window title bar.
     * 
     * Effective for window forms with title bar and three-button area.
     * If using Stage model, this interface needs to be used after loadContent() or setUIContent() takes effect.
     * 
     * Corresponds to HarmonyOS API: window.on('windowTitleButtonRectChange')
     * 
     * @param context Application context
     */
    private fun bindTitleButtonRectListener(context: Context) {
        if (titleButtonRectCallback != null) {
            unbindTitleButtonRectListener(context)
        }

        val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
            .call("getMainWindowSync").asJsObject()
        val func = win["on"]
        val callback = jsFunction(this) { rectData: JsObject? ->
            if (rectData == null) return@jsFunction
            try {
                val widthVp = rectData["width"].asInt() ?: return@jsFunction
                val heightVp = rectData["height"].asInt() ?: return@jsFunction
                val density = currentDensity()
                windowTitleButton = PlatformInsetsValues(
                    0,
                    (heightVp * density).toInt(),
                    (widthVp * density).toInt(),
                    0
                )
            } catch (_: Exception) {
                // Swallow parsing errors
            }
        }
        memScoped {
            val result = alloc<napi_valueVar>()
            val status = napi_call_function(
                JsEnv.env(),
                win.jsValue,
                func,
                2UL,
                arrayOf(
                    JsEnv.createStringUtf8("windowTitleButtonRectChange"),
                    callback.jsValue
                ).toCValues(),
                result.ptr
            )
            if (status != napi_ok) {
                val errMsg = clearNapiException()
                kLog.w("PlatformInsetsHolder: bindTitleButtonRectListener - not supported: $errMsg")
                callback.dispose()
            } else {
                titleButtonRectCallback = callback
            }
        }
    }

    /**
     * Disable listening for changes in the rectangular area of minimize, maximize, and close buttons on the window title bar.
     * 
     * Effective for window forms with title bar and three-button area.
     * If using Stage model, this interface needs to be used after loadContent() or setUIContent() takes effect.
     * 
     * Corresponds to HarmonyOS API: window.off('windowTitleButtonRectChange')
     * 
     * @param context Application context
     */
    private fun unbindTitleButtonRectListener(context: Context) {
        val callback = titleButtonRectCallback
        if (callback == null) return

        val win = context.rawValue.asJsObject()["windowStage"].asJsObject()
            .call("getMainWindowSync").asJsObject()
        val func = win["off"]
        memScoped {
            val result = alloc<napi_valueVar>()
            val status = napi_call_function(
                JsEnv.env(),
                win.jsValue,
                func,
                2UL,
                arrayOf(
                    JsEnv.createStringUtf8("windowTitleButtonRectChange"),
                    callback.jsValue
                ).toCValues(),
                result.ptr
            )
            if (status != napi_ok) {
                clearNapiException()
            }
        }
        callback.dispose()
        this.titleButtonRectCallback = null
    }

    /**
     * Initialize free window Decor avoidance information.
     * If getWindowDecorVisible returns true, then top = getWindowDecorHeight(), otherwise 0.
     */
    private fun initWindowDecorInsets(context: Context): PlatformInsetsValues {
        if (!WindowDecorApiSupport.isSupported(context)) {
            return PlatformInsetsValues.Zero
        }
        return queryWindowDecorInsetsOrNull(context) ?: PlatformInsetsValues.Zero
    }

    private fun queryWindowDecorInsetsOrNull(context: Context): PlatformInsetsValues? {
        val decorHeightVp = queryWindowDecorHeightOrNull(context) ?: return null
        return PlatformInsetsValues(left = 0, top = (decorHeightVp * currentDensity()).toInt(), right = 0, bottom = 0)
    }

    private fun initWindowTitleButtonInsets(context: Context): PlatformInsetsValues {
        return queryWindowTitleButtonInsetsOrNull(context) ?: PlatformInsetsValues.Zero
    }

    private fun queryWindowTitleButtonInsetsOrNull(context: Context): PlatformInsetsValues? {
        val rect = queryTitleButtonRectOrNull(context) ?: return null
        val density = currentDensity()
        val heightPx = (rect.height * density).toInt()
        val widthPx = (rect.width * density).toInt()
        return PlatformInsetsValues(left = 0, top = heightPx, right = widthPx, bottom = 0)
    }

    private fun currentDensity(): Float =
        (owner as? InternalArkUIViewController)?.density ?: 1f

    companion object {
        @Composable
        fun current(): PlatformInsetsHolder {
            return LocalPlatformInsetsHolder.current
        }

    }

    /** Only title-bar geometry is queried; avoid areas retain their own event-driven updates. */
    internal fun refreshWindowChrome() {
        try {
            if (WindowDecorApiSupport.isSupported(owner.context)) {
                queryWindowDecorInsetsOrNull(owner.context)?.let { windowDecor = it }
            }
        } catch (e: Throwable) {
            kLog.w("PlatformInsetsHolder: windowDecor refresh failed: ${e.message}")
        }
        try {
            queryWindowTitleButtonInsetsOrNull(owner.context)?.let { windowTitleButton = it }
        } catch (e: Throwable) {
            kLog.w("PlatformInsetsHolder: titleButtons refresh failed: ${e.message}")
        }
    }

    internal fun refreshAfterDensityChange() = refreshWindowChrome()
}

@InternalComposeApi
@Immutable
class PlatformInsetsValues(val left: Int, val top: Int, val right: Int, val bottom: Int) {

    companion object {
        val Zero = PlatformInsetsValues(0, 0, 0, 0)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is PlatformInsetsValues) {
            return false
        }

        return left == other.left &&
            top == other.top &&
            right == other.right &&
            bottom == other.bottom
    }

    override fun hashCode(): Int {
        var result = left
        result = 31 * result + top
        result = 31 * result + right
        result = 31 * result + bottom
        return result
    }

    override fun toString(): String =
        "PlatformInsetsValues(left=$left, top=$top, right=$right, bottom=$bottom)"
}

@InternalComposeApi
@Immutable
class PlatformAvoidRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height

    companion object {
        val Zero = PlatformAvoidRect(0, 0, 0, 0)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is PlatformAvoidRect) {
            return false
        }

        return left == other.left &&
            top == other.top &&
            width == other.width &&
            height == other.height
    }

    override fun hashCode(): Int {
        var result = left
        result = 31 * result + top
        result = 31 * result + width
        result = 31 * result + height
        return result
    }

    override fun toString(): String =
        "PlatformAvoidRect(left=$left, top=$top, width=$width, height=$height)"
}

@InternalComposeApi
@Immutable
class PlatformAvoidArea(
    val visible: Boolean,
    val topRect: PlatformAvoidRect,
    val leftRect: PlatformAvoidRect,
    val rightRect: PlatformAvoidRect,
    val bottomRect: PlatformAvoidRect
) {
    companion object {
        val Zero = PlatformAvoidArea(
            visible = false,
            topRect = PlatformAvoidRect.Zero,
            leftRect = PlatformAvoidRect.Zero,
            rightRect = PlatformAvoidRect.Zero,
            bottomRect = PlatformAvoidRect.Zero
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is PlatformAvoidArea) {
            return false
        }

        return visible == other.visible &&
            topRect == other.topRect &&
            leftRect == other.leftRect &&
            rightRect == other.rightRect &&
            bottomRect == other.bottomRect
    }

    override fun hashCode(): Int {
        var result = visible.hashCode()
        result = 31 * result + topRect.hashCode()
        result = 31 * result + leftRect.hashCode()
        result = 31 * result + rightRect.hashCode()
        result = 31 * result + bottomRect.hashCode()
        return result
    }

    override fun toString(): String =
        "PlatformAvoidArea(visible=$visible, topRect=$topRect, leftRect=$leftRect, " +
            "rightRect=$rightRect, bottomRect=$bottomRect)"
}

private enum class AvoidAreaType(val platformValue: Int) {
    TYPE_SYSTEM(0), // actually is statusBars
    TYPE_CUTOUT(1),
    TYPE_SYSTEM_GESTURE(2),
    TYPE_KEYBOARD(3),
    TYPE_NAVIGATION_INDICATOR(4)
}

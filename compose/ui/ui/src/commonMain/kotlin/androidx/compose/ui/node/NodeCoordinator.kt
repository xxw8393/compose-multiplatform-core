/*
 * Copyright 2022 The Android Open Source Project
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

package androidx.compose.ui.node

import androidx.collection.MutableObjectIntMap
import androidx.collection.MutableScatterSet
import androidx.collection.mutableObjectIntMapOf
import androidx.collection.mutableScatterSetOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.MutableRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.DefaultCameraDistance
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.NodeComponentType
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.ReusableGraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.isIdentity
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.input.pointer.MatrixPositionCalculator
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.internal.checkPrecondition
import androidx.compose.ui.internal.checkPreconditionNotNull
import androidx.compose.ui.internal.requirePrecondition
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LookaheadLayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.isImportantForAccessibility
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.minus
import androidx.compose.ui.unit.plus
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.toRect
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.fastIsFinite

/** Measurable and Placeable type that has a position. */
internal abstract class NodeCoordinator(override val layoutNode: LayoutNode) :
    LookaheadCapablePlaceable(), Measurable, LayoutCoordinates, OwnerScope {

    internal var forcePlaceWithLookaheadOffset: Boolean = false
    internal var forceMeasureWithLookaheadConstraints: Boolean = false
    abstract val tail: Modifier.Node

    internal var wrapped: NodeCoordinator? = null
    internal var wrappedBy: NodeCoordinator? = null

    override val layoutDirection: LayoutDirection
        get() = layoutNode.layoutDirection

    override val density: Float
        get() = layoutNode.density.density

    override val fontScale: Float
        get() = layoutNode.density.fontScale

    override val parent: LookaheadCapablePlaceable?
        get() = wrappedBy

    override val coordinates: LayoutCoordinates
        get() = this

    override val introducesMotionFrameOfReference: Boolean
        get() = isPlacedUnderMotionFrameOfReference

    private var released = false

    private fun headNode(includeTail: Boolean): Modifier.Node? {
        return if (layoutNode.outerCoordinator === this) {
            layoutNode.nodes.head
        } else if (includeTail) {
            wrappedBy?.tail?.child
        } else {
            wrappedBy?.tail
        }
    }

    inline fun visitNodes(mask: Int, includeTail: Boolean, block: (Modifier.Node) -> Unit) {
        val stopNode = if (includeTail) tail else (tail.parent ?: return)
        var node: Modifier.Node? = headNode(includeTail)
        while (node != null) {
            if (node.aggregateChildKindSet and mask == 0) return
            if (node.kindSet and mask != 0) block(node)
            if (node === stopNode) break
            node = node.child
        }
    }

    inline fun <reified T> visitNodes(type: NodeKind<T>, block: (T) -> Unit) {
        visitNodes(type.mask, type.includeSelfInTraversal) { it.dispatchForKind(type, block) }
    }

    private fun hasNode(type: NodeKind<*>): Boolean {
        // region Tencent Code: Avoid both boxing Boolean values and invoking equals on them.
        // return headNode(type.includeSelfInTraversal)?.has(type) == true

        val node = headNode(type.includeSelfInTraversal) ?: return false
        return node.has(type)
        // endregion
    }

    fun head(type: NodeKind<*>): Modifier.Node? {
        visitNodes(type.mask, type.includeSelfInTraversal) {
            return it
        }
        return null
    }

    // Size exposed to LayoutCoordinates.
    final override val size: IntSize
        get() = measuredSize

    private var isClipping: Boolean = false

    protected var layerBlock: (GraphicsLayerScope.() -> Unit)? = null
        private set

    private var layerDensity: Density = layoutNode.density
    private var layerLayoutDirection: LayoutDirection = layoutNode.layoutDirection

    private var lastLayerAlpha: Float = 0.8f

    // region Ohos
    // Framework auto-detected visibility / component type of the node backing this layer.
    // Used to pass per-node debug info (visibility + Image type) down to the
    // system side (OHRender -> NodeOp::DEBUG_INFO, currently logged there as a replacement for
    // the not-yet-available OH_ArkUI_RenderNodeUtils_SetDebugInfo system API).
    private var lastLayerVisible: Boolean = true
    private var lastComponentType: Int = NodeComponentType.Unset

    // Ohos(V1.8 lazy reuse pool far-end hiding): when true, this coordinator's LayoutNode is
    // the content root of a lazy-list reuse-pool slot judged FAR from the viewport (see
    // SubcomposeLayout's ReusePoolVisibilityPolicy + LazyLayout's per-contentType distance
    // policy: of the <=7 retained deactivated slots per contentType, the farthest ones are
    // hidden while the nearest KeepVisibleSlotsPerType stay "hot"). Set/cleared by
    // LayoutNodeSubcompositionsState whenever the pool membership changes; checked (self +
    // ancestor chain, so nested lazy layouts compose correctly) by isEffectivelyVisible().
    internal var reusePoolForcedInvisible = false
        set(value) {
            if (field != value) {
                field = value
                updateAutoVisibility()
            }
        }

    // endregion

    fun isTransparent(): Boolean {
        if (
            layer != null &&
                (lastLayerAlpha <= 0f || (purgeableVisibilityEnabled && !lastLayerVisible))
        )
            return true
        return this.wrappedBy?.isTransparent() ?: return false
    }

    // region Ohos
    /**
     * Framework-level (business-transparent) visibility judgment. VIEWPORT-LEVEL policy (V1.9,
     * uniform for ALL component types — supersedes the V1.6 page-level policy):
     * - visible: attached, placed, inside the root (window) bounds, own alpha > 0, and no ancestor
     *   layer with alpha <= 0 or forced-invisible flag
     * - invisible: off-screen (scrolled out of the viewport, lazy prefetch/beyond-bounds buffer, or
     *   unplaced — e.g. a precomposed prefetch slot), in the lazy reuse pool (via
     *   [reusePoolForcedInvisible], set with KeepVisibleSlotsPerType = 0), hidden with a keep-alive
     *   page (ancestor alpha <= 0), or fully transparent itself Off-screen items of every component
     *   type and every page report invisible — the framework-visible "memory-releasable" signal.
     */
    private fun isEffectivelyVisible(): Boolean {
        // region Ohos(viewport-level visibility, V1.9: applies to ALL component types)
        // VIEWPORT-LEVEL policy (V1.6 page-level + V1.8 reuse-pool + V1.9 geometry): a node
        // reports invisible as soon as it is off-screen — unplaced (a precomposed prefetch
        // slot waiting for the next measure pass, or a not-yet-placed fresh node; the first
        // in-placement-pass evaluation happens before isPlaced is committed and is
        // self-corrected on the first draw frame), outside the root bounds (scrolled out of
        // the viewport / kept in the lazy prefetch or beyond-bounds buffer), in the lazy
        // reuse pool (reusePoolForcedInvisible, see SubcomposeLayout's pool policy), hidden
        // with a keep-alive page (an ancestor layer with alpha <= 0), fully transparent
        // itself, or detached (the detach hook in onLayoutNodeDetach reports the final
        // invisible state before destruction).
        if (!isAttached) return false
        // Ohos(V1.8 lazy reuse pool): deactivated slots of the lazy reuse pool that are far
        // from the viewport are forced invisible (the same memory-releasable signal as a
        // hidden page). Both the node's own flag and the ancestor chain are checked so that
        // nested lazy layouts compose correctly — an outer pool's far-end slot dominates the
        // state of every inner pool inside it (the inner pool may mark its own slots visible
        // again while reusing, which must not resurrect the hidden outer subtree).
        if (reusePoolForcedInvisible) return false
        if (lastLayerAlpha <= 0f) return false
        // Ohos(V1.9 viewport geometry): unplaced nodes (prefetch / precomposed / not yet
        // placed) and nodes outside the root (window) bounds report invisible.
        if (!layoutNode.isPlaced) return false
        if (!isWithinRootViewport()) return false
        return !anyAncestorObscuring()
        // endregion
    }

    /**
     * Ohos(V1.9): approximates the window-space bounds check for this coordinator. The wrappedBy
     * chain spans LayoutNodes all the way up to the root's outer coordinator, so summing the
     * placeable positions along it yields the offset of this coordinator within the root. Layer
     * transforms applied inside graphicsLayer blocks are ignored — an acceptable approximation for
     * viewport membership. The root coordinator's Placeable size approximates the window content
     * bounds; before the first layout it is zero and the check is skipped (everything is treated as
     * visible) to avoid a startup storm of invisible reports that the first draw frame would have
     * to self-correct anyway.
     */
    private fun isWithinRootViewport(): Boolean {
        var x = position.x
        var y = position.y
        var c = wrappedBy
        while (c != null) {
            x += c.position.x
            y += c.position.y
            c = c.wrappedBy
        }
        var rootNode = layoutNode
        while (rootNode.parent != null) {
            rootNode = rootNode.parent!!
        }
        val rootCoordinator = rootNode.outerCoordinator
        val rootWidth = rootCoordinator.width
        val rootHeight = rootCoordinator.height
        if (rootWidth <= 0 || rootHeight <= 0) return true
        return !(x + width <= 0f ||
            x >= rootWidth.toFloat() ||
            y + height <= 0f ||
            y >= rootHeight.toFloat())
    }

    // endregion

    /**
     * Image-only component type inference. An [androidx.compose.foundation.Image] is identified by
     * [Role.Image], or by [androidx.compose.ui.draw.PainterNode]'s draw hint when the image is
     * decorative and carries no semantics. Every other component stays [NodeComponentType.Unknown].
     */
    private fun getLayerComponentType(): Int {
        if (!purgeableVisibilityEnabled) return NodeComponentType.Unset
        if (!isAttached || layoutNode.isDeactivated) return lastComponentType
        if (hasImageDrawHint()) return NodeComponentType.Image
        val ownRole =
            Snapshot.withoutReadObservation {
                layoutNode.semanticsConfiguration?.getOrNull(SemanticsProperties.Role)
            }
        if (ownRole == Role.Image) return NodeComponentType.Image
        val childRole =
            Snapshot.withoutReadObservation {
                layoutNode.children
                    .firstOrNull()
                    ?.semanticsConfiguration
                    ?.getOrNull(SemanticsProperties.Role)
            }
        if (childRole == Role.Image) return NodeComponentType.Image
        return NodeComponentType.Unknown
    }

    // PainterNode overrides componentTypeHint to Image. Manual full-chain walk instead of
    // visitNodes(Nodes.Draw): the kindSet aggregate short-circuit in visitNodes can skip this
    // coordinator's chain segment depending on which coordinator the caller is (e.g. the outer
    // coordinator of an Image whose paint node sits late in the chain).
    private fun hasImageDrawHint(): Boolean {
        var node = headNode(true)
        while (node != null) {
            if (node is DrawModifierNode && node.componentTypeHint == NodeComponentType.Image) {
                return true
            }
            node = node.child
        }
        return false
    }

    /**
     * Re-evaluates the framework auto visibility (and reports it to the layer) outside of
     * [updateLayerParameters], e.g. when the node's position changed (scroll) or while it is
     * deactivated/not placed and still being drawn.
     */
    private fun updateAutoVisibility() {
        if (!purgeableVisibilityEnabled) return
        val visible = isEffectivelyVisible()
        if (visible != lastLayerVisible) {
            lastLayerVisible = visible
            layer?.updateAutoVisibility(visible, lastComponentType)
        }
    }

    // region Ohos
    // (V1.9: the former chain-only cascadeVisibilityReeval was folded into
    // cascadeVisibilityReevalSubtree — scroll re-evaluation must reach descendant layers
    // such as an Image's clipToBounds layer inside a scrolled item.)

    // Ohos(Image page-level visibility): see isEffectivelyVisible.

    /**
     * True when any ancestor layer is fully transparent (alpha <= 0) — i.e. the page hosting this
     * node is hidden by a keep-alive container (e.g. a tab page kept composed but hidden with
     * graphicsLayer { alpha = 0f }). Only whole-layer transparency counts as "page hidden";
     * partially transparent layers (0 < alpha < 1) keep the content visible. This deliberately
     * checks the ancestor's OWN alpha and not its auto-detected visibility: ancestors are usually
     * picture carriers (UNKNOWN type) under the geometric policy, which flip to invisible when
     * scrolled out of the viewport — honoring that would mark every buffered Image invisible, the
     * opposite of the page-level goal.
     *
     * Ohos(V1.8): also returns true when any ancestor coordinator carries the lazy reuse pool's
     * forced-invisible flag (a far-end reuse slot of an outer lazy layout). See
     * [reusePoolForcedInvisible].
     */
    private fun anyAncestorObscuring(): Boolean {
        // The wrappedBy chain spans LayoutNodes (a child's outer coordinator links to the
        // parent's inner coordinator), so this single walk reaches every ancestor coordinator.
        var c = wrappedBy
        while (c != null) {
            if (c.reusePoolForcedInvisible) return true
            if (c.layer != null && c.lastLayerAlpha <= 0f) return true
            c = c.wrappedBy
        }
        // Redundant safety net via the LayoutNode parent chain: guards against any code path
        // where the wrappedBy cross links are inconsistent.
        var ancestor = layoutNode.parent
        while (ancestor != null) {
            var found = false
            ancestor.forEachCoordinatorIncludingInner {
                if (
                    !found &&
                        (it.reusePoolForcedInvisible ||
                            (it.layer != null && it.lastLayerAlpha <= 0f))
                ) {
                    found = true
                }
            }
            if (found) return true
            ancestor = ancestor.parent
        }
        return false
    }

    /**
     * Re-evaluates the auto visibility of every layer-holding coordinator in the subtree rooted at
     * this coordinator's LayoutNode. Triggered when a layer's alpha crosses the fully-transparent
     * boundary (a keep-alive page hidden/shown) and, Ohos(V1.8), when the lazy reuse pool's
     * forced-invisible flag flips on a slot's content root: descendant layers get no invalidation
     * of their own in either case — their params are unchanged and a deactivated pool item is not
     * drawn at all — so without this cascade they would keep a stale visibility (e.g. a pool Image
     * would never report visible=0 through the ancestor-chain check in isEffectivelyVisible).
     */
    internal fun cascadeVisibilityReevalSubtree() {
        if (!purgeableVisibilityEnabled) return
        // File-level, not per coordinator: the walk recurses through child instances.
        // Only the outermost call brackets the native pin batch.
        val trace = tracePurgeableVisibilityPass
        if (trace == null || purgeableVisibilityPassActive) {
            reevalVisibilitySubtree()
            return
        }
        purgeableVisibilityPassActive = true
        try {
            trace { reevalVisibilitySubtree() }
        } finally {
            purgeableVisibilityPassActive = false
        }
    }

    private fun reevalVisibilitySubtree() {
        var c: NodeCoordinator? = layoutNode.outerCoordinator
        while (c != null) {
            if (c.layer != null) {
                c.updateAutoVisibility()
            }
            c = c.wrapped
        }
        layoutNode.forEachChild { child -> child.outerCoordinator.cascadeVisibilityReevalSubtree() }
    }

    // endregion
    // endregion

    override val alignmentLinesOwner: AlignmentLinesOwner
        get() = layoutNode.layoutDelegate.alignmentLinesOwner

    override val child: LookaheadCapablePlaceable?
        get() = wrapped

    override fun replace() {
        val explicitLayer = explicitLayer
        if (explicitLayer != null) {
            placeAt(position, zIndex, explicitLayer)
        } else {
            placeAt(position, zIndex, layerBlock)
        }
    }

    override val hasMeasureResult: Boolean
        get() = _measureResult != null

    override val isAttached: Boolean
        get() = tail.isAttached

    private var _measureResult: MeasureResult? = null
    override var measureResult: MeasureResult
        get() = _measureResult ?: error(UnmeasuredError)
        internal set(value) {
            val old = _measureResult
            if (value !== old) {
                _measureResult = value
                if (old == null || value.width != old.width || value.height != old.height) {
                    onMeasureResultChanged(value.width, value.height)
                }
                // We do not simply compare against old.alignmentLines in case this is a
                // MutableStateMap and the same instance might be passed.
                if (
                    ((oldAlignmentLines != null && oldAlignmentLines!!.isNotEmpty()) ||
                        value.alignmentLines.isNotEmpty()) &&
                        !compareEquals(oldAlignmentLines, value.alignmentLines)
                ) {
                    alignmentLinesOwner.alignmentLines.onAlignmentsChanged()

                    @Suppress("PrimitiveInCollection")
                    val oldLines =
                        oldAlignmentLines
                            ?: (mutableObjectIntMapOf<AlignmentLine>().also {
                                oldAlignmentLines = it
                            })
                    oldLines.clear()
                    value.alignmentLines.forEach { entry -> oldLines[entry.key] = entry.value }
                }
            }
        }

    abstract var lookaheadDelegate: LookaheadDelegate?
        protected set

    private var oldAlignmentLines: MutableObjectIntMap<AlignmentLine>? = null

    abstract fun ensureLookaheadDelegateCreated()

    override val providedAlignmentLines: Set<AlignmentLine>
        get() {
            var set: MutableScatterSet<AlignmentLine>? = null
            var coordinator: NodeCoordinator? = this
            while (coordinator != null) {
                val alignmentLines = coordinator._measureResult?.alignmentLines
                if (alignmentLines?.isNotEmpty() == true) {
                    if (set == null) {
                        set = mutableScatterSetOf()
                    }
                    set.addAll(alignmentLines.keys)
                }
                coordinator = coordinator.wrapped
            }
            @Suppress("AsCollectionCall")
            return set?.asSet() ?: emptySet()
        }

    /**
     * Called when the width or height of [measureResult] change. The object instance pointed to by
     * [measureResult] may or may not have changed.
     */
    protected open fun onMeasureResultChanged(width: Int, height: Int) {
        val layer = layer
        if (layer != null) {
            layer.resize(IntSize(width, height))
        } else {
            // if the node is not placed then this change will not be visible
            if (layoutNode.isPlaced) {
                wrappedBy?.invalidateLayer()
            }
        }
        measuredSize = IntSize(width, height)
        if (layerBlock != null) {
            updateLayerParameters(invokeOnLayoutChange = false)
        }
        visitNodes(Nodes.Draw) { it.onMeasureResultChanged() }
        layoutNode.owner?.onLayoutChange(layoutNode)
        layoutNode.onCoordinatorRectChanged(this)
    }

    override var position: IntOffset = IntOffset.Zero
        protected set

    var zIndex: Float = 0f
        protected set

    override val parentData: Any?
        get() {
            // NOTE: If you make changes to this getter, please check the generated bytecode to
            // ensure no extra allocation is made. See the note below.
            if (layoutNode.nodes.has(Nodes.ParentData)) {
                val thisNode = tail
                // NOTE: Keep this mutable variable scoped inside the if statement. When moved
                // to the outer scope of get(), this causes the compiler to generate a
                // Ref$ObjectRef instance on every call of this getter.
                var data: Any? = null
                layoutNode.nodes.tailToHead { node ->
                    if (node.isKind(Nodes.ParentData)) {
                        node.dispatchForKind(Nodes.ParentData) {
                            data = with(it) { layoutNode.density.modifyParentData(data) }
                        }
                    }
                    if (node === thisNode) return@tailToHead
                }
                return data
            }
            return null
        }

    internal fun onCoordinatesUsed() {
        layoutNode.layoutDelegate.onCoordinatesUsed()
    }

    final override val parentLayoutCoordinates: LayoutCoordinates?
        get() {
            checkPrecondition(isAttached) {
                val builder = StringBuilder(ExpectAttachedLayoutCoordinates)
                var node: LayoutNode? = layoutNode
                while (node != null) {
                    builder.appendLine()
                    builder.append("|")
                    builder.append(node)
                    builder.append(" isAttached=")
                    builder.append(node.isAttached)
                    builder.append(" modifier=")
                    builder.append(node.modifier)
                    builder.append(" tail=")
                    builder.append(tail)
                    node = node.parent
                }
                builder.toString()
            }
            onCoordinatesUsed()
            return layoutNode.outerCoordinator.wrappedBy
        }

    final override val parentCoordinates: LayoutCoordinates?
        get() {
            checkPrecondition(isAttached) { ExpectAttachedLayoutCoordinates }
            onCoordinatesUsed()
            return wrappedBy
        }

    private var _rectCache: MutableRect? = null
    protected val rectCache: MutableRect
        get() = _rectCache ?: MutableRect(0f, 0f, 0f, 0f).also { _rectCache = it }

    private val snapshotObserver
        get() = layoutNode.requireOwner().snapshotObserver

    /** The current layer's positional attributes. */
    private var layerPositionalProperties: LayerPositionalProperties? = null

    internal val lastMeasurementConstraints: Constraints
        get() = measurementConstraints

    /** [lastShape] is accessed in the graphics layer modifier node and propagated to semantics. */
    internal var lastShape: Shape = RectangleShape

    /**
     * [lastOutlineBounds] is accessed in the graphics layer modifier node and propagated to
     * semantics.
     *
     * [lastOutlineBounds] is the rect of the outline used to clip this node, rounded to match
     * measured size behavior. This rect accounts for any transformations made to the outline and
     * represents the final, visible node bounds after clipping. Use this rect for node bounds when
     * it is not empty and [lastClip] is true.
     */
    internal var lastOutlineBounds = Rect.Zero

    /** True when [lastOutlineBounds] should be used for node bounds size and positioning. */
    private val useOutline: Boolean
        get() = lastClip && !lastOutlineBounds.isEmpty

    /**
     * Holder rect to store the most recently seen, raw, graphics layer outline bounds.
     *
     * This is used to compare whether the graphics layer has updated its outline bounds and a new
     * [lastOutlineBounds] should be calculated. For correct, last seen node bounds, use
     * [lastOutlineBounds].
     */
    private var graphicsOutlineBoundsCache = Rect.Zero

    /** [lastClip] is accessed in the graphics layer modifier node for semantics. */
    internal var lastClip: Boolean = false
    /** Whether layer block was invoked, used for semantics invalidation and property access. */
    internal var wasLayerBlockInvoked: Boolean = false

    protected inline fun performingMeasure(
        constraints: Constraints,
        crossinline block: () -> Placeable,
    ): Placeable {
        measurementConstraints = constraints
        return block()
    }

    fun onMeasured() {
        if (hasNode(Nodes.OnRemeasured)) {
            Snapshot.withoutReadObservation {
                visitNodes(Nodes.OnRemeasured) { it.onRemeasured(measuredSize) }
            }
        }
    }

    fun onUnplaced() {
        if (hasNode(Nodes.Unplaced)) {
            visitNodes(Nodes.Unplaced) { it.onUnplaced() }
        }
    }

    /** Places the modified child. */
    /*@CallSuper*/
    override fun placeAt(
        position: IntOffset,
        zIndex: Float,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        if (forcePlaceWithLookaheadOffset) {
            placeSelf(lookaheadDelegate!!.position, zIndex, layerBlock, null)
        } else {
            placeSelf(position, zIndex, layerBlock, null)
        }
    }

    override fun placeAt(position: IntOffset, zIndex: Float, layer: GraphicsLayer) {
        if (forcePlaceWithLookaheadOffset) {
            placeSelf(lookaheadDelegate!!.position, zIndex, null, layer)
        } else {
            placeSelf(position, zIndex, null, layer)
        }
    }

    private fun placeSelf(
        position: IntOffset,
        zIndex: Float,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        explicitLayer: GraphicsLayer?,
    ) {
        if (explicitLayer != null) {
            requirePrecondition(layerBlock == null) {
                "both ways to create layers shouldn't be used together"
            }
            if (this.explicitLayer !== explicitLayer) {
                // reset previous layer object first if the explicitLayer changed
                this.explicitLayer = null
                updateLayerBlock(null)
                this.explicitLayer = explicitLayer
            }
            if (layer == null) {
                layer =
                    layoutNode
                        .requireOwner()
                        .createLayer(drawBlock, invalidateParentLayer, explicitLayer)
                        .apply {
                            resize(measuredSize)
                            updateLayerPosition(this)
                        }
                layoutNode.innerLayerCoordinatorIsDirty = true
                invalidateParentLayer()
            }
        } else {
            if (this.explicitLayer != null) {
                this.explicitLayer = null
                // we need to first release the OwnedLayer created for explicitLayer
                // as we don't support updating the same OwnedLayer object from using
                // explicit layer to implicit one.
                updateLayerBlock(null)
            }
            updateLayerBlock(layerBlock)
        }
        if (this.position != position) {
            layoutNode.requireOwner().voteFrameRate(FrameRateCategory.High.value)
            this.position = position
            // region Ohos
            // Position changed (e.g. a scroll container re-placing its content root every
            // scroll frame): inner children keep their own positions, so they get no
            // re-evaluation trigger when they scroll in/out of the viewport. Cascade one
            // visibility re-evaluation down the subtree right here (this coordinator may
            // have no layer itself — e.g. verticalScroll's plain content root — so the
            // cascade must not depend on updateAutoVisibility being called on THIS node).
            // Ohos(V1.9): the cascade now covers the WHOLE subtree (not just this node's
            // coordinator chain): descendant layers (e.g. an Image's clipToBounds layer
            // inside a scrolled item) keep their own positions while the item root scrolls,
            // so they rely on the viewport re-evaluation being pushed from the moving
            // ancestor — without this they would keep a stale visibility when the item
            // crosses the viewport boundary.
            cascadeVisibilityReevalSubtree()
            // endregion
            val layer = layer
            if (layer != null) {
                updateLayerPosition(layer)
            } else {
                wrappedBy?.invalidateLayer()
            }
            layoutNode.onCoordinatorRectChanged(this)
            invalidateAlignmentLinesFromPositionChange()
            layoutNode.owner?.onLayoutChange(layoutNode)
        }
        this.zIndex = zIndex
        if (this === layoutNode.outerCoordinator && !isPlacingForAlignment) {
            layoutNode.requireOwner().rectManager.recalculateRectIfDirty(layoutNode)
        }
        if (!isPlacingForAlignment) {
            captureRulersIfNeeded(measureResult)
        }
    }

    fun releaseLayer() {
        if (layer != null) {
            if (explicitLayer != null) {
                explicitLayer = null
            }
            updateLayerBlock(null)

            // as we removed the layer the node was placed with, we have to request relayout in
            // case the node will be reused in future. during the relayout the layer will be
            // recreated again if needed.
            layoutNode.requestRelayout()
        }
    }

    fun placeSelfApparentToRealOffset(
        position: IntOffset,
        zIndex: Float,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        layer: GraphicsLayer?,
    ) {
        placeSelf(position + apparentToRealOffset, zIndex, layerBlock, layer)
    }

    /** Draws the content of the LayoutNode */
    fun draw(canvas: Canvas, graphicsLayer: GraphicsLayer?) {
        val layer = layer
        // region Ohos
        val drawPhase = layoutNode.owner?.drawPhase
        // Deactivated (e.g. LazyColumn items kept for reuse) or unplaced nodes keep being drawn
        // each frame; re-evaluate their auto visibility here (cheap: only for such nodes) so
        // that they eventually report invisible to the system side.
        // Also self-correct placed nodes still marked invisible: the first evaluation ran
        // inside the placement pass, before `isPlaced` was committed (see placeSelf ->
        // onNodePlaced ordering), so freshly created on-screen nodes are initially reported
        // invisible. Re-evaluating here flips them to visible on the first draw frame.
        // Ohos(V1.6 page-level visibility, universal): every layer-holding node re-evaluates
        // on each recorded draw, self-correcting any stale state whenever the layer re-records.
        // (Page hide/show itself is covered by the alpha-crossing cascade in
        // updateLayerParameters — recordings may be cached across frames.)
        if (layer != null) {
            updateAutoVisibility()
        }
        // endregion
        if (layer != null) {
            // region Ohos
            val claimedTopLayer = drawPhase?.beginLayerDraw(layer) ?: false
            // endregion
            layer.drawLayer(canvas, graphicsLayer)
            // region Ohos
            drawPhase?.endLayerDraw(layer, claimedTopLayer)
            // endregion
        } else {
            // region Ohos
            // Recording pass: before the top layer is found, recurse into draw modifiers without
            // writing the outer canvas.
            if (drawPhase?.shouldRecurseWithoutTranslate() == true) {
                drawContainedDrawModifiers(canvas, graphicsLayer)
                return
            }
            // endregion
            val x = position.x.toFloat()
            val y = position.y.toFloat()
            canvas.translate(x, y)
            drawContainedDrawModifiers(canvas, graphicsLayer)
            canvas.translate(-x, -y)
        }
    }

    // endregion

    private fun drawContainedDrawModifiers(canvas: Canvas, graphicsLayer: GraphicsLayer?) {
        val head = head(Nodes.Draw)
        if (head == null) {
            performDraw(canvas, graphicsLayer)
        } else {
            val drawScope = layoutNode.mDrawScope
            drawScope.draw(canvas, size.toSize(), this, head, graphicsLayer)
        }
    }

    open fun performDraw(canvas: Canvas, graphicsLayer: GraphicsLayer?) {
        wrapped?.draw(canvas, graphicsLayer)
    }

    fun onPlaced() {
        visitNodes(Nodes.OnPlaced) { it.onPlaced(this) }
    }

    private var drawBlockParentLayer: GraphicsLayer? = null
    private var drawBlockCanvas: Canvas? = null

    private var _drawBlock: ((Canvas, GraphicsLayer?) -> Unit)? = null

    // implementation of draw block passed to the OwnedLayer
    private val drawBlock: (Canvas, GraphicsLayer?) -> Unit
        get() {
            var block = _drawBlock
            if (block == null) {
                val drawBlockCallToDrawModifiers = {
                    drawContainedDrawModifiers(drawBlockCanvas!!, drawBlockParentLayer)
                }
                block = { canvas, parentLayer ->
                    if (layoutNode.isPlaced) {
                        this.drawBlockCanvas = canvas
                        this.drawBlockParentLayer = parentLayer
                        snapshotObserver.observeReads(
                            this,
                            onCommitAffectingLayer,
                            drawBlockCallToDrawModifiers,
                        )
                        lastLayerDrawingWasSkipped = false
                    } else {
                        // The invalidation is requested even for nodes which are not placed. As we
                        // are not going to display them we skip the drawing. It is safe to just
                        // draw nothing as the layer will be invalidated again when the node will be
                        // finally placed.
                        lastLayerDrawingWasSkipped = true
                    }
                }
                _drawBlock = block
            }
            return block
        }

    fun updateLayerBlock(
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        forceUpdateLayerParameters: Boolean = false,
    ) {
        requirePrecondition(layerBlock == null || explicitLayer == null) {
            "layerBlock can't be provided when explicitLayer is provided"
        }
        val layoutNode = layoutNode
        val updateParameters =
            forceUpdateLayerParameters ||
                this.layerBlock !== layerBlock ||
                layerDensity != layoutNode.density ||
                layerLayoutDirection != layoutNode.layoutDirection
        this.layerDensity = layoutNode.density
        this.layerLayoutDirection = layoutNode.layoutDirection

        if (layoutNode.isAttached && layerBlock != null) {
            this.layerBlock = layerBlock
            if (layer == null) {
                layer =
                    layoutNode.requireOwner().createLayer(drawBlock, invalidateParentLayer).apply {
                        resize(measuredSize)
                        move(position)
                    }
                updateLayerParameters()
                layoutNode.innerLayerCoordinatorIsDirty = true
                invalidateParentLayer()
            } else if (updateParameters) {
                updateLayerParameters()
            }
        } else {
            this.layerBlock = null
            layer?.let {
                if (!it.underlyingMatrix.isIdentity()) {
                    layoutNode.onCoordinatorRectChanged(this)
                }
                it.destroy()
                layer = null
                layoutNode.innerLayerCoordinatorIsDirty = true
                invalidateParentLayer()
                if (isAttached && layoutNode.isPlaced) {
                    layoutNode.owner?.onLayoutChange(layoutNode)
                }
            }
            lastLayerDrawingWasSkipped = false
        }
    }

    /** returns true if some of the positional properties did change. */
    private fun updateLayerParameters(invokeOnLayoutChange: Boolean = true) {
        if (explicitLayer != null) {
            // the parameters of the explicit layers are configured differently.
            return
        }
        val layer = layer
        if (layer != null) {
            val layerBlock =
                checkPreconditionNotNull(layerBlock) {
                    "updateLayerParameters requires a non-null layerBlock"
                }
            graphicsLayerScope.reset()
            graphicsLayerScope.graphicsDensity = layoutNode.density
            graphicsLayerScope.layoutDirection = layoutNode.layoutDirection
            graphicsLayerScope.size = size.toSize()
            var hasOutlineBoundsChanged = false
            snapshotObserver.observeReads(this, onCommitAffectingLayerParams) {
                layerBlock.invoke(graphicsLayerScope)
                val hasShapeChanged = lastShape != graphicsLayerScope.shape
                val hasClipChanged = lastClip != graphicsLayerScope.clip
                graphicsLayerScope.updateOutline()
                hasOutlineBoundsChanged =
                    graphicsOutlineBoundsCache != graphicsLayerScope.outline?.bounds
                if (hasShapeChanged || hasClipChanged || hasOutlineBoundsChanged) {
                    lastShape = graphicsLayerScope.shape
                    lastClip = graphicsLayerScope.clip
                    graphicsOutlineBoundsCache = graphicsLayerScope.outline?.bounds ?: Rect.Zero
                    lastOutlineBounds =
                        graphicsLayerScope.outline?.bounds?.roundToIntRect()?.toRect() ?: Rect.Zero
                    if (wasLayerBlockInvoked && (hasClipChanged || (lastClip && hasShapeChanged))) {
                        // Semantics are already applied by the time the layer block is invoked for
                        // the first time, so we only invalidate semantics after subsequent layer
                        // block invocations and if clip changed or shape changed and clip == true.
                        layoutNode.invalidateSemantics()
                    }
                }
                wasLayerBlockInvoked = true
            }
            // region Ohos
            // Framework auto-detected visibility + component type (debug info for the system
            // side). Must be set after the layerBlock so it is not overwritten by user code.
            // Update lastLayerAlpha first so the alpha=0 check uses this frame's value.
            if (purgeableVisibilityEnabled) {
                val prevLayerAlpha = lastLayerAlpha
                lastLayerAlpha = graphicsLayerScope.alpha
                // Ohos(Image page-level visibility): the component type must be evaluated BEFORE
                // the visibility — Image nodes follow the page-level policy (see
                // isEffectivelyVisible) which dispatches on the type, so the type has to be known
                // when the visibility is computed (avoids a first-frame geometric misjudgement).
                val componentType = getLayerComponentType()
                if (componentType != NodeComponentType.Unset) {
                    graphicsLayerScope.componentType = componentType
                    lastComponentType = componentType
                }
                val autoVisible = isEffectivelyVisible()
                graphicsLayerScope.visible = autoVisible
                lastLayerVisible = autoVisible
                // Ohos(Image page-level visibility): when this layer's alpha crosses the fully
                // transparent boundary (a keep-alive page hidden/shown via graphicsLayer alpha),
                // descendant layers get no invalidation of their own — cascade one re-evaluation
                // into the subtree so page-level Images flip promptly.
                if ((prevLayerAlpha > 0f) != (lastLayerAlpha > 0f)) {
                    cascadeVisibilityReevalSubtree()
                }
            }
            // endregion
            val layerPositionalProperties =
                layerPositionalProperties
                    ?: LayerPositionalProperties().also { layerPositionalProperties = it }
            tmpLayerPositionalProperties.copyFrom(layerPositionalProperties)
            layerPositionalProperties.copyFrom(graphicsLayerScope)
            layer.updateLayerProperties(graphicsLayerScope)
            val wasClipping = isClipping
            isClipping = graphicsLayerScope.clip
            lastLayerAlpha = graphicsLayerScope.alpha
            val positionalPropertiesChanged =
                !tmpLayerPositionalProperties.hasSameValuesAs(layerPositionalProperties)
            if (
                invokeOnLayoutChange &&
                    (positionalPropertiesChanged ||
                        wasClipping != isClipping ||
                        hasOutlineBoundsChanged)
            ) {
                layoutNode.owner?.onLayoutChange(layoutNode)
            }
            if (positionalPropertiesChanged) {
                val layoutNode = layoutNode
                layoutNode.onCoordinatorRectChanged(this)
                if (layoutNode.globallyPositionedObservers > 0) {
                    layoutNode.requireOwner().requestOnPositionedCallback(layoutNode)
                }
            }
        } else {
            checkPrecondition(layerBlock == null) { "null layer with a non-null layerBlock" }
        }
    }

    private val invalidateParentLayer: () -> Unit = {
        wrappedBy?.invalidateLayer()
        // region Ohos
        if (OhosParallelRenderConfiguration.isEnabled()) {
            val layer = layer
            if (!released && isAttached && layer != null) {
                if (this.parentLayerNode == null) {
                    layoutNode.requireOwner()?.setTopLayerInvalid(true)
                }
            }
        }
        // endregion
    }

    /**
     * True when the last drawing of this layer didn't draw the real content as the LayoutNode
     * containing this layer was not placed by the parent.
     */
    internal var lastLayerDrawingWasSkipped = false
        private set

    // region Tencent Code
    private val parentLayerNode: NodeCoordinator?
        get() {
            return if (wrappedBy?.layer == null) {
                wrappedBy?.parentLayerNode
            } else {
                wrappedBy
            }
        }

    // endregion

    var layer: OwnedLayer? = null
        private set

    private var explicitLayer: GraphicsLayer? = null

    override val isValidOwnerScope: Boolean
        get() = layer != null && !released && layoutNode.isAttached

    val minimumTouchTargetSize: Size
        get() = with(layerDensity) { layoutNode.viewConfiguration.minimumTouchTargetSize.toSize() }

    /**
     * Executes a hit test for this [NodeCoordinator].
     *
     * @param hitTestSource The hit test specifics for pointer input or semantics
     * @param pointerPosition The tested pointer position, which is relative to the
     *   [NodeCoordinator].
     * @param hitTestResult The parent [HitTestResult] that any hit should be added to.
     * @param pointerType The [PointerType] of the source input. Touch sources allow for minimum
     *   touch target. Semantics hit tests always treat hits as needing minimum touch target.
     * @param isInLayer `true` if the touch event is in the layer of this and all parents or `false`
     *   if it is outside the layer, but within the minimum touch target of the edge of the layer.
     *   This can only be `false` when [pointerType] is [PointerType.Touch] or else a layer miss
     *   means the event will be clipped out.
     */
    fun hitTest(
        hitTestSource: HitTestSource,
        pointerPosition: Offset,
        hitTestResult: HitTestResult,
        pointerType: PointerType,
        isInLayer: Boolean,
    ) {
        val head = head(hitTestSource.entityType())
        if (!withinLayerBounds(pointerPosition)) {
            // This missed the clip, but if this layout is too small and this is within the
            // minimum touch target, we still consider it a hit.
            if (pointerType == PointerType.Touch) {
                val distanceFromEdge =
                    distanceInMinimumTouchTarget(pointerPosition, minimumTouchTargetSize)
                if (
                    distanceFromEdge.fastIsFinite() &&
                        hitTestResult.isHitInMinimumTouchTargetBetter(distanceFromEdge, false)
                ) {
                    head.hitNear(
                        hitTestSource,
                        pointerPosition,
                        hitTestResult,
                        pointerType,
                        false,
                        distanceFromEdge,
                    )
                } // else it is a complete miss.
            }
        } else if (head == null) {
            hitTestChild(hitTestSource, pointerPosition, hitTestResult, pointerType, isInLayer)
        } else if (isPointerInBounds(pointerPosition)) {
            // A real hit
            head.hit(hitTestSource, pointerPosition, hitTestResult, pointerType, isInLayer)
        } else {
            val distanceFromEdge =
                if (pointerType != PointerType.Touch) Float.POSITIVE_INFINITY
                else {
                    distanceInMinimumTouchTarget(pointerPosition, minimumTouchTargetSize)
                }
            val isHitInMinimumTouchTargetBetter =
                distanceFromEdge.fastIsFinite() &&
                    hitTestResult.isHitInMinimumTouchTargetBetter(distanceFromEdge, isInLayer)

            head.outOfBoundsHit(
                hitTestSource,
                pointerPosition,
                hitTestResult,
                pointerType,
                isInLayer,
                distanceFromEdge,
                isHitInMinimumTouchTargetBetter,
            )
        }
    }

    /**
     * The [NodeCoordinator] had a hit in bounds and can record any children in the [hitTestResult].
     */
    private fun Modifier.Node?.hit(
        hitTestSource: HitTestSource,
        pointerPosition: Offset,
        hitTestResult: HitTestResult,
        pointerType: PointerType,
        isInLayer: Boolean,
    ) {
        if (this == null) {
            hitTestChild(hitTestSource, pointerPosition, hitTestResult, pointerType, isInLayer)
        } else if (!hitTestSource.shouldHitTest(this)) {
            // Transparent pass-through, as this node should be ignored by the hit test.
            nextUntil(hitTestSource.entityType(), Nodes.Layout)
                .hit(hitTestSource, pointerPosition, hitTestResult, pointerType, isInLayer)
        } else {
            hitTestResult.hit(this, isInLayer) {
                nextUntil(hitTestSource.entityType(), Nodes.Layout)
                    .hit(hitTestSource, pointerPosition, hitTestResult, pointerType, isInLayer)
            }
        }
    }

    /**
     * The pointer lands outside the node's bounds. There are three cases we have to handle:
     * 1. hitNear: if the nodes is smaller than the minimumTouchTargetSize, it's touch bounds will
     *    be expanded to the minimal touch target size.
     * 2. hitExpandedTouchBounds: if the nodes has a expanded touch bounds.
     * 3. speculativeHit: if the hit misses this node, but its child can still get the pointer
     *    event.
     *
     * The complication is when touch bounds overlaps, there are 3 possibilities:
     * 1. hit in this node's expanded touch bounds or minimum touch target bounds overlaps with a
     *    direct hit in the other node. The node with direct hit will get the event.
     * 2. hit in this node's expanded touch bounds overlaps with other node's expanded touch bounds.
     *    Both nodes will get the event.
     * 3. hit in this node's expanded touch bounds overlaps with the other node's minimum touch
     *    touch bounds. The node with expanded touch bounds will get the event.
     *
     * The logic to handle the hit priority is implemented in [HitTestResult.speculativeHit] and
     * [HitTestResult.hitExpandedTouchBounds].
     */
    private fun Modifier.Node?.outOfBoundsHit(
        hitTestSource: HitTestSource,
        pointerPosition: Offset,
        hitTestResult: HitTestResult,
        pointerType: PointerType,
        isInLayer: Boolean,
        distanceFromEdge: Float,
        isHitInMinimumTouchTargetBetter: Boolean,
    ) {
        if (this == null) {
            hitTestChild(hitTestSource, pointerPosition, hitTestResult, pointerType, isInLayer)
        } else if (!hitTestSource.shouldHitTest(this)) {
            // Transparent pass-through, as this node should be ignored by the hit test.
            nextUntil(hitTestSource.entityType(), Nodes.Layout)
                .outOfBoundsHit(
                    hitTestSource,
                    pointerPosition,
                    hitTestResult,
                    pointerType,
                    isInLayer,
                    distanceFromEdge,
                    isHitInMinimumTouchTargetBetter,
                )
        } else if (isInExpandedTouchBounds(pointerPosition, pointerType)) {
            hitTestResult.hitExpandedTouchBounds(this, isInLayer) {
                nextUntil(hitTestSource.entityType(), Nodes.Layout)
                    .outOfBoundsHit(
                        hitTestSource,
                        pointerPosition,
                        hitTestResult,
                        pointerType,
                        isInLayer,
                        distanceFromEdge,
                        isHitInMinimumTouchTargetBetter,
                    )
            }
        } else if (isHitInMinimumTouchTargetBetter) {
            hitNear(
                hitTestSource,
                pointerPosition,
                hitTestResult,
                pointerType,
                isInLayer,
                distanceFromEdge,
            )
        } else {
            speculativeHit(
                hitTestSource,
                pointerPosition,
                hitTestResult,
                pointerType,
                isInLayer,
                distanceFromEdge,
            )
        }
    }

    /**
     * The [NodeCoordinator] had a hit [distanceFromEdge] from the bounds and it is within the
     * minimum touch target distance, so it should be recorded as such in the [hitTestResult].
     */
    private fun Modifier.Node?.hitNear(
        hitTestSource: HitTestSource,
        pointerPosition: Offset,
        hitTestResult: HitTestResult,
        pointerType: PointerType,
        isInLayer: Boolean,
        distanceFromEdge: Float,
    ) {
        if (this == null) {
            hitTestChild(hitTestSource, pointerPosition, hitTestResult, pointerType, isInLayer)
        } else if (!hitTestSource.shouldHitTest(this)) {
            // Transparent pass-through, as this node should be ignored by the hit test.
            nextUntil(hitTestSource.entityType(), Nodes.Layout)
                .hitNear(
                    hitTestSource,
                    pointerPosition,
                    hitTestResult,
                    pointerType,
                    isInLayer,
                    distanceFromEdge,
                )
        } else {
            // Hit closer than existing handlers, so just record it
            hitTestResult.hitInMinimumTouchTarget(this, distanceFromEdge, isInLayer) {
                nextUntil(hitTestSource.entityType(), Nodes.Layout)
                    .outOfBoundsHit(
                        hitTestSource,
                        pointerPosition,
                        hitTestResult,
                        pointerType,
                        isInLayer,
                        distanceFromEdge,
                        isHitInMinimumTouchTargetBetter = true,
                    )
            }
        }
    }

    /**
     * The [NodeCoordinator] had a miss, but it hasn't been clipped out. The child must be checked
     * to see if it hit.
     */
    private fun Modifier.Node?.speculativeHit(
        hitTestSource: HitTestSource,
        pointerPosition: Offset,
        hitTestResult: HitTestResult,
        pointerType: PointerType,
        isInLayer: Boolean,
        distanceFromEdge: Float,
    ) {
        if (this == null) {
            hitTestChild(hitTestSource, pointerPosition, hitTestResult, pointerType, isInLayer)
        } else if (!hitTestSource.shouldHitTest(this)) {
            // Transparent pass-through, as this node should be ignored by the hit test.
            nextUntil(hitTestSource.entityType(), Nodes.Layout)
                .speculativeHit(
                    hitTestSource,
                    pointerPosition,
                    hitTestResult,
                    pointerType,
                    isInLayer,
                    distanceFromEdge,
                )
        } else if (hitTestSource.interceptOutOfBoundsChildEvents(this)) {
            // We only want to replace the existing touch target if there are better
            // hits in the children
            hitTestResult.speculativeHit(this, distanceFromEdge, isInLayer) {
                nextUntil(hitTestSource.entityType(), Nodes.Layout)
                    .outOfBoundsHit(
                        hitTestSource,
                        pointerPosition,
                        hitTestResult,
                        pointerType,
                        isInLayer,
                        distanceFromEdge,
                        isHitInMinimumTouchTargetBetter = false,
                    )
            }
        } else {
            nextUntil(hitTestSource.entityType(), Nodes.Layout)
                .outOfBoundsHit(
                    hitTestSource,
                    pointerPosition,
                    hitTestResult,
                    pointerType,
                    isInLayer,
                    distanceFromEdge,
                    isHitInMinimumTouchTargetBetter = false,
                )
        }
    }

    /**
     * Helper method to check if the pointer is inside the node's expanded touch bounds. This only
     * applies to pointer input modifier nodes whose [PointerInputModifierNode.touchBoundsExpansion]
     * is not null.
     */
    private fun Modifier.Node?.isInExpandedTouchBounds(
        pointerPosition: Offset,
        pointerType: PointerType,
    ): Boolean {
        if (this == null) {
            return false
        }
        // The expanded touch bounds only works for stylus at this moment.
        if (pointerType != PointerType.Stylus && pointerType != PointerType.Eraser) {
            return false
        }
        dispatchForKind(Nodes.PointerInput) {
            // We only check for the node itself or the first delegate PointerInputModifierNode.
            val expansion = it.touchBoundsExpansion
            return pointerPosition.x >= -expansion.computeLeft(layoutDirection) &&
                pointerPosition.x < measuredWidth + expansion.computeRight(layoutDirection) &&
                pointerPosition.y >= -expansion.top &&
                pointerPosition.y < measuredHeight + expansion.bottom
        }
        return false
    }

    /** Do a [hitTest] on the children of this [NodeCoordinator]. */
    open fun hitTestChild(
        hitTestSource: HitTestSource,
        pointerPosition: Offset,
        hitTestResult: HitTestResult,
        pointerType: PointerType,
        isInLayer: Boolean,
    ) {
        // Also, keep looking to see if we also might hit any children.
        // This avoids checking layer bounds twice as when we call super.hitTest()
        val wrapped = wrapped
        if (wrapped != null) {
            val positionInWrapped = wrapped.fromParentPosition(pointerPosition)
            wrapped.hitTest(hitTestSource, positionInWrapped, hitTestResult, pointerType, isInLayer)
        }
    }

    /** Returns the bounds of this [NodeCoordinator], including the minimum touch target. */
    fun touchBoundsInRoot(): Rect {
        if (!isAttached) {
            return Rect.Zero
        }

        val root = findRootCoordinates()

        val bounds = rectCache
        val padding = calculateMinimumTouchTargetPadding(minimumTouchTargetSize)
        val left = if (useOutline) lastOutlineBounds.left else 0f
        val top = if (useOutline) lastOutlineBounds.top else 0f
        val right = if (useOutline) lastOutlineBounds.right else measuredWidth.toFloat()
        val bottom = if (useOutline) lastOutlineBounds.bottom else measuredHeight.toFloat()

        bounds.left = left - padding.width
        bounds.top = top - padding.height
        bounds.right = right + padding.width
        bounds.bottom = bottom + padding.height

        var coordinator: NodeCoordinator = this
        while (coordinator !== root) {
            coordinator.rectInParent(
                bounds,
                clipBounds = false,
                clipToMinimumTouchTargetSize = true,
            )
            if (bounds.isEmpty) {
                return Rect.Zero
            }

            coordinator = coordinator.wrappedBy!!
        }
        return bounds.toRect()
    }

    override fun screenToLocal(relativeToScreen: Offset): Offset {
        checkPrecondition(isAttached) { ExpectAttachedLayoutCoordinates }
        val owner = layoutNode.requireOwner()
        val positionInRoot = owner.screenToLocal(relativeToScreen)
        val root = findRootCoordinates()
        return localPositionOf(root, positionInRoot)
    }

    override fun localToScreen(relativeToLocal: Offset): Offset {
        checkPrecondition(isAttached) { ExpectAttachedLayoutCoordinates }
        val positionInRoot = localToRoot(relativeToLocal)
        val owner = layoutNode.requireOwner()
        return owner.localToScreen(positionInRoot)
    }

    override fun windowToLocal(relativeToWindow: Offset): Offset {
        checkPrecondition(isAttached) { ExpectAttachedLayoutCoordinates }
        val root = findRootCoordinates()
        val positionInRoot =
            layoutNode.requireOwner().calculateLocalPosition(relativeToWindow) -
                root.positionInRoot()
        return localPositionOf(root, positionInRoot)
    }

    override fun localToWindow(relativeToLocal: Offset): Offset {
        val positionInRoot = localToRoot(relativeToLocal)
        val owner = layoutNode.requireOwner()
        return owner.calculatePositionInWindow(positionInRoot)
    }

    private fun LayoutCoordinates.toCoordinator() =
        (this as? LookaheadLayoutCoordinates)?.coordinator ?: this as NodeCoordinator

    override fun localPositionOf(
        sourceCoordinates: LayoutCoordinates,
        relativeToSource: Offset,
    ): Offset =
        localPositionOf(
            sourceCoordinates = sourceCoordinates,
            relativeToSource = relativeToSource,
            includeMotionFrameOfReference = true,
        )

    override fun localPositionOf(
        sourceCoordinates: LayoutCoordinates,
        relativeToSource: Offset,
        includeMotionFrameOfReference: Boolean,
    ): Offset {
        if (sourceCoordinates is LookaheadLayoutCoordinates) {
            sourceCoordinates.coordinator.onCoordinatesUsed()
            return -sourceCoordinates.localPositionOf(
                sourceCoordinates = this,
                relativeToSource = -relativeToSource,
                includeMotionFrameOfReference = includeMotionFrameOfReference,
            )
        }

        val nodeCoordinator = sourceCoordinates.toCoordinator()
        nodeCoordinator.onCoordinatesUsed()
        val commonAncestor = findCommonAncestor(nodeCoordinator)

        var position = relativeToSource
        var coordinator = nodeCoordinator
        while (coordinator !== commonAncestor) {
            position = coordinator.toParentPosition(position, includeMotionFrameOfReference)
            coordinator = coordinator.wrappedBy!!
        }

        return ancestorToLocal(commonAncestor, position, includeMotionFrameOfReference)
    }

    override fun transformFrom(sourceCoordinates: LayoutCoordinates, matrix: Matrix) {
        val coordinator = sourceCoordinates.toCoordinator()
        coordinator.onCoordinatesUsed()
        val commonAncestor = findCommonAncestor(coordinator)

        matrix.reset()
        // Transform from the source to the common ancestor
        coordinator.transformToAncestor(commonAncestor, matrix)
        // Transform from the common ancestor to this
        transformFromAncestor(commonAncestor, matrix)
    }

    override fun transformToScreen(matrix: Matrix) {
        val owner = layoutNode.requireOwner()
        val rootCoordinator = findRootCoordinates().toCoordinator()
        transformToAncestor(rootCoordinator, matrix)
        if (owner is MatrixPositionCalculator) {
            // Only Android owner supports direct matrix manipulations,
            // This API had to be Android-only in the first place.
            owner.localToScreen(matrix)
        } else {
            // Fallback: try to extract just position
            val screenPosition = rootCoordinator.positionOnScreen()
            if (screenPosition.isSpecified) {
                matrix.translate(screenPosition.x, screenPosition.y, 0f)
            }
        }
    }

    private fun transformToAncestor(ancestor: NodeCoordinator, matrix: Matrix) {
        var wrapper = this
        while (wrapper != ancestor) {
            wrapper.layer?.transform(matrix)
            val position = wrapper.position
            if (position != IntOffset.Zero) {
                tmpMatrix.reset()
                tmpMatrix.translate(position.x.toFloat(), position.y.toFloat())
                matrix.timesAssign(tmpMatrix)
            }
            wrapper = wrapper.wrappedBy!!
        }
    }

    private fun transformFromAncestor(ancestor: NodeCoordinator, matrix: Matrix) {
        if (ancestor != this) {
            wrappedBy!!.transformFromAncestor(ancestor, matrix)
            if (position != IntOffset.Zero) {
                tmpMatrix.reset()
                tmpMatrix.translate(-position.x.toFloat(), -position.y.toFloat())
                matrix.timesAssign(tmpMatrix)
            }
            layer?.inverseTransform(matrix)
        }
    }

    override fun localBoundingBoxOf(
        sourceCoordinates: LayoutCoordinates,
        clipBounds: Boolean,
    ): Rect {
        checkPrecondition(isAttached) { ExpectAttachedLayoutCoordinates }
        checkPrecondition(sourceCoordinates.isAttached) {
            "LayoutCoordinates $sourceCoordinates is not attached!"
        }
        val srcCoordinator = sourceCoordinates.toCoordinator()
        srcCoordinator.onCoordinatesUsed()
        val commonAncestor = findCommonAncestor(srcCoordinator)

        val bounds = rectCache
        bounds.left = 0f
        bounds.top = 0f
        bounds.right = sourceCoordinates.size.width.toFloat()
        bounds.bottom = sourceCoordinates.size.height.toFloat()

        var coordinator = srcCoordinator
        while (coordinator !== commonAncestor) {
            coordinator.rectInParent(bounds, clipBounds)
            if (bounds.isEmpty) {
                return Rect.Zero
            }

            coordinator = coordinator.wrappedBy!!
        }

        ancestorToLocal(commonAncestor, bounds, clipBounds)
        return bounds.toRect()
    }

    private fun ancestorToLocal(
        ancestor: NodeCoordinator,
        offset: Offset,
        includeMotionFrameOfReference: Boolean,
    ): Offset {
        if (ancestor === this) {
            return offset
        }
        val wrappedBy = wrappedBy
        if (wrappedBy == null || ancestor == wrappedBy) {
            return fromParentPosition(offset, includeMotionFrameOfReference)
        }
        return fromParentPosition(
            position = wrappedBy.ancestorToLocal(ancestor, offset, includeMotionFrameOfReference),
            includeMotionFrameOfReference = includeMotionFrameOfReference,
        )
    }

    private fun ancestorToLocal(ancestor: NodeCoordinator, rect: MutableRect, clipBounds: Boolean) {
        if (ancestor === this) {
            return
        }
        wrappedBy?.ancestorToLocal(ancestor, rect, clipBounds)
        return fromParentRect(rect, clipBounds)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun localToRoot(relativeToLocal: Offset): Offset {
        checkPrecondition(isAttached) { ExpectAttachedLayoutCoordinates }
        onCoordinatesUsed()
        var coordinator: NodeCoordinator? = this
        var position = relativeToLocal
        while (coordinator != null) {
            val layoutNode = coordinator.layoutNode
            if (
                coordinator === layoutNode.outerCoordinator &&
                    !layoutNode.hasPositionalLayerTransformationsInOffsetFromRoot
            ) {
                val offsetFromRectList =
                    layoutNode.requireOwner().rectManager.getOffsetFromRectListFor(layoutNode)
                if (offsetFromRectList != IntOffset.Max) {
                    return position + offsetFromRectList
                }
            }
            position = coordinator.toParentPosition(position)
            coordinator = coordinator.wrappedBy
        }
        return position
    }

    protected inline fun withPositionTranslation(canvas: Canvas, block: (Canvas) -> Unit) {
        val x = position.x.toFloat()
        val y = position.y.toFloat()
        canvas.translate(x, y)
        block(canvas)
        canvas.translate(-x, -y)
    }

    /**
     * Converts [position] in the local coordinate system to a [Offset] in the
     * [parentLayoutCoordinates] coordinate system.
     */
    open fun toParentPosition(
        position: Offset,
        includeMotionFrameOfReference: Boolean = true,
    ): Offset {
        val layer = layer
        val targetPosition = layer?.mapOffset(position, inverse = false) ?: position
        return if (!includeMotionFrameOfReference && isPlacedUnderMotionFrameOfReference) {
            targetPosition
        } else {
            targetPosition + this.position
        }
    }

    // region Tencent Code uikit
    private fun updateLayerHierarchy(layer: OwnedLayer) {
        // TODO: parent layer may be changed according to the layer block updates
        //  of layout nodes.
        layer.updateParentLayer(parentLayerNode?.layer)
    }

    private fun updateLayerPosition(layer: OwnedLayer) {
        val parentLayerNode = this.parentLayerNode
        layer.move(position)
        // region Ohos
        // Position changed (e.g. scroll): re-evaluate the framework auto visibility so nodes
        // scrolled out of the viewport report invisible to the system side.
        updateAutoVisibility()
        // endregion
    }

    // endregion

    /**
     * Converts [position] in the [parentLayoutCoordinates] coordinate system to a [Offset] in the
     * local coordinate system.
     */
    open fun fromParentPosition(
        position: Offset,
        includeMotionFrameOfReference: Boolean = true,
    ): Offset {
        val relativeToPosition =
            if (!includeMotionFrameOfReference && this.isPlacedUnderMotionFrameOfReference) {
                position
            } else {
                position - this.position
            }
        val layer = layer
        return layer?.mapOffset(relativeToPosition, inverse = true) ?: relativeToPosition
    }

    protected fun drawBorder(canvas: Canvas, paint: Paint) {
        canvas.drawRect(
            left = 0.5f,
            top = 0.5f,
            right = measuredSize.width.toFloat() - 0.5f,
            bottom = measuredSize.height.toFloat() - 0.5f,
            paint = paint,
        )
    }

    /**
     * This will be called when the [LayoutNode] associated with this [NodeCoordinator] is detached
     * from the [Owner].
     */
    fun onLayoutNodeDetach() {
        // region Ohos(page-level visibility, V1.6: applies to ALL component types)
        // The node is being detached from the composition (e.g. its page was switched away
        // with if/AnimatedContent/route switching and is being destroyed). Report the final
        // invisible state BEFORE releaseLayer() tears down the carrier chain (layer ->
        // skiko RenderNode -> picture) — after release there is nowhere to forward the debug
        // info to. This is the audit trail for destructive page switches: the hilog
        // "RenderNodeDebug" sequence shows the visible=0 pushes right before destruction.
        val layer = this.layer
        if (purgeableVisibilityEnabled && layer != null && lastLayerVisible) {
            lastLayerVisible = false
            layer.updateAutoVisibility(false, lastComponentType)
        }
        // endregion
        // we release the layer as the node might be moved to another owner
        releaseLayer()
        if (layoutNode.isPlaced) {
            onUnplaced()
        }
    }

    /**
     * This will be called when the [LayoutNode] associated with this [NodeCoordinator] is released
     * or when the [NodeCoordinator] is released (will not be used anymore).
     */
    fun onRelease() {
        released = true
        // It is important to call invalidateParentLayer() here, even though updateLayerBlock() may
        // call it. The reason is because we end up calling this from the bottom up, which means
        // that if we have two layout modifiers getting removed, where the parent one has a layer
        // and the bottom one doesn't, the parent layer gets invalidated but then removed, leaving
        // no layers invalidated. By always calling this, we ensure that after all nodes are
        // removed at least one layer is invalidated.
        invalidateParentLayer()
        releaseLayer()
        if (position != IntOffset.Zero) {
            layoutNode.onCoordinatorRectChanged(this)
        }
    }

    /**
     * Modifies bounds to be in the parent NodeCoordinator's coordinates, including clipping, if
     * [clipBounds] is true. If [clipToMinimumTouchTargetSize] is true and the layer clips, then the
     * clip bounds are extended to allow minimum touch target extended area.
     */
    internal fun rectInParent(
        bounds: MutableRect,
        clipBounds: Boolean,
        clipToMinimumTouchTargetSize: Boolean = false,
    ) {
        val layer = layer
        if (layer != null) {
            if (isClipping) {
                if (clipToMinimumTouchTargetSize) {
                    val minTouch = minimumTouchTargetSize
                    val (left, top) = calculateMinimumTouchTargetOffset(bounds, minTouch)
                    val (width, height) = size
                    val right =
                        minOf(width + minTouch.width, maxOf(width.toFloat(), left + minTouch.width))
                    val bottom =
                        minOf(
                            height + minTouch.height,
                            maxOf(height.toFloat(), top + minTouch.height),
                        )
                    bounds.intersect(left, top, right, bottom)
                } else if (clipBounds) {
                    bounds.intersect(0f, 0f, size.width.toFloat(), size.height.toFloat())
                }
                if (bounds.isEmpty) {
                    return
                }
            }
            layer.mapBounds(bounds, inverse = false)
        }

        val x = position.x
        bounds.left += x
        bounds.right += x

        val y = position.y
        bounds.top += y
        bounds.bottom += y
    }

    /**
     * Modifies bounds in the parent's coordinates to be in this NodeCoordinator's coordinates,
     * including clipping, if [clipBounds] is true.
     */
    private fun fromParentRect(bounds: MutableRect, clipBounds: Boolean) {
        val x = position.x
        bounds.left -= x
        bounds.right -= x

        val y = position.y
        bounds.top -= y
        bounds.bottom -= y

        val layer = layer
        if (layer != null) {
            layer.mapBounds(bounds, inverse = true)
            if (isClipping && clipBounds) {
                bounds.intersect(0f, 0f, size.width.toFloat(), size.height.toFloat())
                if (bounds.isEmpty) {
                    return
                }
            }
        }
    }

    protected fun withinLayerBounds(pointerPosition: Offset): Boolean {
        if (!pointerPosition.isFinite) {
            return false
        }
        val layer = layer
        return layer == null || !isClipping || layer.isInLayer(pointerPosition)
    }

    /**
     * Whether a pointer that is relative to the [NodeCoordinator] is in the bounds of this
     * NodeCoordinator.
     */
    protected fun isPointerInBounds(pointerPosition: Offset): Boolean {
        val x = pointerPosition.x
        val y = pointerPosition.y
        return x >= 0f && y >= 0f && x < measuredWidth && y < measuredHeight
    }

    /** Invalidates the layer that this coordinator will draw into. */
    open fun invalidateLayer() {
        val layer = layer
        if (layer != null) {
            layer.invalidate()
        } else {
            wrappedBy?.invalidateLayer()
        }
    }

    /**
     * Called when [LayoutNode.modifier] has changed and all the NodeCoordinators have been
     * configured.
     */
    open fun onLayoutModifierNodeChanged() {
        layer?.invalidate()
    }

    internal fun findCommonAncestor(other: NodeCoordinator): NodeCoordinator {
        var ancestor1 = other.layoutNode
        var ancestor2 = layoutNode
        if (ancestor1 === ancestor2) {
            val otherNode = other.tail
            // They are on the same node, but we don't know which is the deeper of the two
            tail.visitLocalAncestors(Nodes.Layout.mask) { if (it === otherNode) return other }
            return this
        }

        while (ancestor1.depth > ancestor2.depth) {
            ancestor1 = ancestor1.parent!!
        }

        while (ancestor2.depth > ancestor1.depth) {
            ancestor2 = ancestor2.parent!!
        }

        while (ancestor1 !== ancestor2) {
            val parent1 = ancestor1.parent
            val parent2 = ancestor2.parent
            if (parent1 == null || parent2 == null) {
                throw IllegalArgumentException("layouts are not part of the same hierarchy")
            }
            ancestor1 = parent1
            ancestor2 = parent2
        }

        return when {
            ancestor2 === layoutNode -> this
            ancestor1 === other.layoutNode -> other
            else -> ancestor1.innerCoordinator
        }
    }

    fun shouldSharePointerInputWithSiblings(): Boolean {
        val start = headNode(Nodes.PointerInput.includeSelfInTraversal) ?: return false

        if (start.isAttached) {
            // We have to check both the self and local descendants, because the `start` can also
            // be a `PointerInputModifierNode` (when the first modifier node on the LayoutNode is
            // a `PointerInputModifierNode`).
            start.visitSelfAndLocalDescendants(Nodes.PointerInput) {
                if (it.sharePointerInputWithSiblings()) return true
            }
        }

        return false
    }

    private fun offsetFromEdge(pointerPosition: Offset): Offset {
        val x = pointerPosition.x
        val horizontal = maxOf(0f, if (x < 0) -x else x - measuredWidth)
        val y = pointerPosition.y
        val vertical = maxOf(0f, if (y < 0) -y else y - measuredHeight)

        return Offset(horizontal, vertical)
    }

    /**
     * Returns the additional amount on the horizontal and vertical dimensions that this extends
     * beyond [width] and [height] on all sides. This takes into account [minimumTouchTargetSize]
     * and [measuredSize] vs. [width] and [height].
     */
    protected fun calculateMinimumTouchTargetPadding(minimumTouchTargetSize: Size): Size {
        val boundsWidth = if (useOutline) lastOutlineBounds.width else measuredWidth.toFloat()
        val boundsHeight = if (useOutline) lastOutlineBounds.height else measuredHeight.toFloat()
        val widthDiff = minimumTouchTargetSize.width - boundsWidth
        val heightDiff = minimumTouchTargetSize.height - boundsHeight
        return Size(maxOf(0f, widthDiff / 2f), maxOf(0f, heightDiff / 2f))
    }

    /**
     * Returns the offset of the child to give the best minimum touch target to it. If the child is
     * smaller than minimum touch target size, then the offset will be away from the child position
     * such that it is centered within the minimum touch target space, which may be outside of the
     * parent. Otherwise, it will return the child offset.
     */
    protected fun calculateMinimumTouchTargetOffset(
        childRect: MutableRect,
        minimumTouchTargetSize: Size,
    ): Offset {
        val childLeft = childRect.left
        val childTop = childRect.top
        if (
            childRect.right < 0 ||
                childLeft > size.width ||
                childRect.bottom < 0 ||
                childTop > size.height
        ) {
            return Offset.Zero
        }
        val (mttWidth, mttHeight) = minimumTouchTargetSize
        val underWidth = (mttWidth - childRect.width) / 2f
        val left =
            if (underWidth > 0) {
                childLeft - underWidth
            } else {
                childLeft.coerceAtLeast(-mttWidth / 2f)
            }
        val underHeight = (mttHeight - childRect.height) / 2f
        val top =
            if (underHeight > 0) {
                childTop - underHeight
            } else {
                childTop.coerceAtLeast(-mttHeight / 2f)
            }
        return Offset(left, top)
    }

    /**
     * The distance within the [minimumTouchTargetSize] of [pointerPosition] to the layout size. If
     * [pointerPosition] isn't within [minimumTouchTargetSize], then [Float.POSITIVE_INFINITY] is
     * returned.
     */
    protected fun distanceInMinimumTouchTarget(
        pointerPosition: Offset,
        minimumTouchTargetSize: Size,
    ): Float {
        if (
            measuredWidth >= minimumTouchTargetSize.width &&
                measuredHeight >= minimumTouchTargetSize.height
        ) {
            // this layout is big enough that it doesn't qualify for minimum touch targets
            return Float.POSITIVE_INFINITY
        }

        val (width, height) = calculateMinimumTouchTargetPadding(minimumTouchTargetSize)
        val offsetFromEdge = offsetFromEdge(pointerPosition)

        return if (
            (width > 0f || height > 0f) && offsetFromEdge.x <= width && offsetFromEdge.y <= height
        ) {
            offsetFromEdge.getDistanceSquared()
        } else {
            Float.POSITIVE_INFINITY // miss
        }
    }

    /**
     * [LayoutNode.hitTest] and [LayoutNode.hitTestSemantics] are very similar, but the data used in
     * their implementations are different. This extracts the differences between the two methods
     * into a single interface.
     */
    internal interface HitTestSource {
        /** Returns the [NodeKind] for the hit test target. */
        fun entityType(): NodeKind<*>

        /**
         * Pointer input hit tests can intercept child hits when enabled. This returns `true` if the
         * modifier has requested intercepting.
         */
        fun interceptOutOfBoundsChildEvents(node: Modifier.Node): Boolean

        /**
         * Returns false if the parent layout node has a state that suppresses hit testing of its
         * children.
         */
        fun shouldHitTestChildren(parentLayoutNode: LayoutNode): Boolean

        /** Calls a hit test on [layoutNode]. */
        fun childHitTest(
            layoutNode: LayoutNode,
            pointerPosition: Offset,
            hitTestResult: HitTestResult,
            pointerType: PointerType,
            isInLayer: Boolean,
        )

        /**
         * Returns false if the hit test should bypass this node and transparently continue to its
         * children.
         */
        fun shouldHitTest(node: Modifier.Node): Boolean = true

        /**
         * Called when a hit is found within [child] to process the hit and decide whether to share
         * it with siblings.
         *
         * This method provides an opportunity for the [HitTestSource] to process the hit (for
         * example, by calling [HitTestResult.acceptHits] to lock in the hit path depth and allow
         * siblings to also be hit) and to determine whether hit testing should continue to evaluate
         * [child]'s siblings.
         *
         * @param hitTestResult The [HitTestResult] being populated with the hit path.
         * @param child The [LayoutNode] where the hit occurred.
         * @return `true` to continue evaluating the remaining siblings of [child], or `false` to
         *   halt the search and exclusively use the current hit path.
         */
        fun shareWithSiblings(hitTestResult: HitTestResult, child: LayoutNode): Boolean
    }

    internal companion object {
        const val ExpectAttachedLayoutCoordinates =
            "LayoutCoordinate operations are only valid " + "when isAttached is true"
        const val UnmeasuredError = "Asking for measurement result of unmeasured layout modifier"

        private val onCommitAffectingLayerParams: (NodeCoordinator) -> Unit = { coordinator ->
            withComposeStackTrace(coordinator.layoutNode) {
                if (coordinator.isValidOwnerScope) {
                    coordinator.updateLayerParameters()
                }
            }
        }
        private val onCommitAffectingLayer: (NodeCoordinator) -> Unit = { coordinator ->
            coordinator.layer?.invalidate()
        }
        private val graphicsLayerScope = ReusableGraphicsLayerScope()
        private val tmpLayerPositionalProperties = LayerPositionalProperties()

        // Used for matrix calculations. It should not be used for anything that could lead to
        // reentrancy.
        private val tmpMatrix = Matrix()

        /** Hit testing specifics for pointer input. */
        val PointerInputSource =
            object : HitTestSource {
                override fun entityType() = Nodes.PointerInput

                override fun interceptOutOfBoundsChildEvents(node: Modifier.Node): Boolean {
                    node.dispatchForKind(Nodes.PointerInput) {
                        if (it.interceptOutOfBoundsChildEvents()) return true
                    }
                    return false
                }

                override fun shouldHitTestChildren(parentLayoutNode: LayoutNode) = true

                override fun childHitTest(
                    layoutNode: LayoutNode,
                    pointerPosition: Offset,
                    hitTestResult: HitTestResult,
                    pointerType: PointerType,
                    isInLayer: Boolean,
                ) = layoutNode.hitTest(pointerPosition, hitTestResult, pointerType, isInLayer)

                override fun shareWithSiblings(
                    hitTestResult: HitTestResult,
                    child: LayoutNode,
                ): Boolean {
                    if (child.outerCoordinator.shouldSharePointerInputWithSiblings()) {
                        hitTestResult.acceptHits()
                        return true
                    }
                    return false
                }
            }

        /** Hit testing specifics for semantics. */
        val SemanticsSource =
            object : HitTestSource {
                override fun entityType() = Nodes.Semantics

                override fun interceptOutOfBoundsChildEvents(node: Modifier.Node) = false

                override fun shouldHitTestChildren(parentLayoutNode: LayoutNode) =
                    parentLayoutNode.semanticsConfiguration?.isClearingSemantics != true

                override fun childHitTest(
                    layoutNode: LayoutNode,
                    pointerPosition: Offset,
                    hitTestResult: HitTestResult,
                    pointerType: PointerType,
                    isInLayer: Boolean,
                ) =
                    layoutNode.hitTestSemantics(
                        pointerPosition,
                        hitTestResult,
                        pointerType,
                        isInLayer,
                    )

                override fun shouldHitTest(node: Modifier.Node): Boolean {
                    @OptIn(ExperimentalComposeUiApi::class)
                    if (!ComposeUiFlags.isSkipNonImportantSemanticsNodesHitTestEnabled) return true

                    return SemanticsNode(node.requireLayoutNode(), mergingEnabled = false)
                        .isImportantForAccessibility()
                }

                override fun shareWithSiblings(
                    hitTestResult: HitTestResult,
                    child: LayoutNode,
                ): Boolean {
                    // Semantics hit testing never shares pointer input with siblings once a
                    // semantic hit is found.
                    return false
                }
            }
    }
}

@Suppress("PrimitiveInCollection")
private fun compareEquals(
    a: MutableObjectIntMap<AlignmentLine>?,
    b: Map<AlignmentLine, Int>,
): Boolean {
    if (a == null) return false
    if (a.size != b.size) return false

    a.forEach { k, v -> if (b[k] != v) return false }

    return true
}

/**
 * These are the components of a layer that changes the position and may lead to an
 * OnGloballyPositionedCallback.
 */
private class LayerPositionalProperties {
    private var scaleX: Float = 1f
    private var scaleY: Float = 1f
    private var translationX: Float = 0f
    private var translationY: Float = 0f
    private var rotationX: Float = 0f
    private var rotationY: Float = 0f
    private var rotationZ: Float = 0f
    private var cameraDistance: Float = DefaultCameraDistance
    private var transformOrigin: TransformOrigin = TransformOrigin.Center

    fun copyFrom(other: LayerPositionalProperties) {
        scaleX = other.scaleX
        scaleY = other.scaleY
        translationX = other.translationX
        translationY = other.translationY
        rotationX = other.rotationX
        rotationY = other.rotationY
        rotationZ = other.rotationZ
        cameraDistance = other.cameraDistance
        transformOrigin = other.transformOrigin
    }

    fun copyFrom(scope: GraphicsLayerScope) {
        scaleX = scope.scaleX
        scaleY = scope.scaleY
        translationX = scope.translationX
        translationY = scope.translationY
        rotationX = scope.rotationX
        rotationY = scope.rotationY
        rotationZ = scope.rotationZ
        cameraDistance = scope.cameraDistance
        transformOrigin = scope.transformOrigin
    }

    fun hasSameValuesAs(other: LayerPositionalProperties): Boolean {
        return scaleX == other.scaleX &&
            scaleY == other.scaleY &&
            translationX == other.translationX &&
            translationY == other.translationY &&
            rotationX == other.rotationX &&
            rotationY == other.rotationY &&
            rotationZ == other.rotationZ &&
            cameraDistance == other.cameraDistance &&
            transformOrigin == other.transformOrigin
    }
}

/**
 * Fusion OHOS replaces this so one visibility cascade can time every image pin. Null elsewhere: the
 * cascade behaves as before.
 */
internal var purgeableVisibilityEnabled: Boolean = false

internal var tracePurgeableVisibilityPass: ((() -> Unit) -> Unit)? = null

private var purgeableVisibilityPassActive = false

private fun DelegatableNode.nextUntil(type: NodeKind<*>, stopType: NodeKind<*>): Modifier.Node? {
    val child = node.child ?: return null
    if (child.aggregateChildKindSet and type.mask == 0) return null
    var next: Modifier.Node? = child
    while (next != null) {
        val kindSet = next.kindSet
        if (kindSet and stopType.mask != 0) return null
        if (kindSet and type.mask != 0) {
            return next
        }
        next = next.child
    }
    return null
}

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
package androidx.compose.ui.adaptive.grid

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.adaptive.breakpoint.AdaptiveBreakpointDefaults
import androidx.compose.ui.adaptive.breakpoint.BreakpointManager
import androidx.compose.ui.adaptive.breakpoint.WidthBreakpoint
import androidx.compose.ui.adaptive.breakpoint.rememberBreakpointState
import androidx.compose.ui.layout.Measurable

/**
 * Internal grid breakpoint enum; adds **xxl** (default ≥1920dp) on top of framework [WidthBreakpoint] (xs–xl).
 *
 * Default thresholds [DEFAULT_GRID_BREAKPOINT_THRESHOLDS]: 320 / 600 / 840 / 1440 / 1920 (right edges; last tier is xxl).
 */
enum class GridBreakpoint {
    XS,
    SM,
    MD,
    LG,
    XL,
    XXL,
}

/** Default breakpoint thresholds: right edges for xs/sm/md/lg/xl; widths beyond the last threshold map to xxl. */
val DEFAULT_GRID_BREAKPOINT_THRESHOLDS: List<Float> = AdaptiveBreakpointDefaults.GRID_WIDTH_THRESHOLDS

/**
 * Resolves [GridBreakpoint] from container width (dp) and a threshold list.
 * The threshold list must be shorter than [GridBreakpoint] count (at most 5); extras are ignored.
 */
fun resolveGridBreakpoint(
    widthDp: Float,
    thresholds: List<Float> = DEFAULT_GRID_BREAKPOINT_THRESHOLDS,
): GridBreakpoint {
    val values = GridBreakpoint.entries
    // One fewer threshold than enum entries: the last enum (XXL) means "≥ the final threshold".
    val effective = sanitizeGridThresholds(thresholds, DEFAULT_GRID_BREAKPOINT_THRESHOLDS)
    for (i in effective.indices) {
        // Left to right: the first tier where width < threshold[i] wins (opposite of BreakpointManager's >= style).
        if (widthDp < effective[i]) return values[i]
    }
    return values[effective.size]
}

/**
 * Maps framework named width breakpoints to [GridBreakpoint]; xxl is inferred from window width and [xxlThreshold]
 * (system breakpoints only go up to xl).
 */
fun WidthBreakpoint.toGridBreakpoint(
    widthDp: Float,
    xxlThreshold: Float = AdaptiveBreakpointDefaults.GRID_XXL_THRESHOLD_DP,
): GridBreakpoint =
    when (this) {
        WidthBreakpoint.XS -> GridBreakpoint.XS
        WidthBreakpoint.SM -> GridBreakpoint.SM
        WidthBreakpoint.MD -> GridBreakpoint.MD
        WidthBreakpoint.LG -> GridBreakpoint.LG
        // System WidthBreakpoint tops out at XL; grid adds XXL when actual dp ≥ xxlThreshold.
        WidthBreakpoint.XL -> if (widthDp >= xxlThreshold) GridBreakpoint.XXL else GridBreakpoint.XL
    }

/** Responsive size (e.g. gutter) per breakpoint; supports bidirectional inheritance. */
@Immutable
data class GridRowSizeOption(
    val xs: Dp? = null,
    val sm: Dp? = null,
    val md: Dp? = null,
    val lg: Dp? = null,
    val xl: Dp? = null,
    val xxl: Dp? = null,
) {
    private val resolved: Array<Dp> by lazy {
        resolveBidirectionalDp(
            defaults = Array(GridBreakpoint.entries.size) { 0.dp },
            xs = xs,
            sm = sm,
            md = md,
            lg = lg,
            xl = xl,
            xxl = xxl,
        )
    }

    fun valueFor(breakpoint: GridBreakpoint): Dp =
        resolved[breakpoint.ordinal].coerceAtLeast(0.dp)
}

/** Child column span; configurable per breakpoint. */
@Immutable
data class GridSpan(
    val xs: Int? = null,
    val sm: Int? = null,
    val md: Int? = null,
    val lg: Int? = null,
    val xl: Int? = null,
    val xxl: Int? = null,
) {
    private val resolved: IntArray by lazy {
        resolveBidirectionalInt(
            defaults = DEFAULT_SPAN_VALUES,
            xs = xs,
            sm = sm,
            md = md,
            lg = lg,
            xl = xl,
            xxl = xxl,
        )
    }

    fun valueFor(breakpoint: GridBreakpoint): Int =
        resolved[breakpoint.ordinal].coerceAtLeast(0)

    fun isConfigured(): Boolean =
        xs != null || sm != null || md != null || lg != null || xl != null || xxl != null

    companion object {
        fun fromInt(value: Int) = GridSpan(xs = value.coerceAtLeast(0))
    }
}

/** Total columns per row; defaults to {2,4,8,12,12,12} with bidirectional inheritance when unset. */
@Immutable
data class GridColumns(
    val xs: Int? = null,
    val sm: Int? = null,
    val md: Int? = null,
    val lg: Int? = null,
    val xl: Int? = null,
    val xxl: Int? = null,
) {
    private val resolved: IntArray by lazy {
        resolveBidirectionalInt(
            defaults = API_20_DEFAULT_COLUMNS,
            xs = xs,
            sm = sm,
            md = md,
            lg = lg,
            xl = xl,
            xxl = xxl,
        )
    }

    fun valueFor(breakpoint: GridBreakpoint): Int =
        resolved[breakpoint.ordinal].coerceAtLeast(1)

    companion object {
        fun fromInt(value: Int) = GridColumns(xs = value.coerceAtLeast(1))
    }
}

/** Column offset (empty columns to the right). */
@Immutable
data class GridOffset(
    val xs: Int? = null,
    val sm: Int? = null,
    val md: Int? = null,
    val lg: Int? = null,
    val xl: Int? = null,
    val xxl: Int? = null,
) {
    private val resolved: IntArray by lazy {
        resolveBidirectionalInt(
            defaults = DEFAULT_ZERO_VALUES,
            xs = xs,
            sm = sm,
            md = md,
            lg = lg,
            xl = xl,
            xxl = xxl,
        )
    }

    fun valueFor(breakpoint: GridBreakpoint): Int =
        resolved[breakpoint.ordinal].coerceAtLeast(0)

    companion object {
        fun fromInt(value: Int) = GridOffset(xs = value.coerceAtLeast(0))
    }
}

/** Child ordering: items without [isConfigured] come first; configured items sort by ascending value. */
@Immutable
data class GridOrder(
    val xs: Int? = null,
    val sm: Int? = null,
    val md: Int? = null,
    val lg: Int? = null,
    val xl: Int? = null,
    val xxl: Int? = null,
) {
    private val resolved: IntArray by lazy {
        resolveBidirectionalInt(
            defaults = DEFAULT_ZERO_VALUES,
            xs = xs,
            sm = sm,
            md = md,
            lg = lg,
            xl = xl,
            xxl = xxl,
        )
    }

    fun valueFor(breakpoint: GridBreakpoint): Int = resolved[breakpoint.ordinal]

    fun isConfigured(): Boolean =
        xs != null || sm != null || md != null || lg != null || xl != null || xxl != null

    companion object {
        fun fromInt(value: Int) = GridOrder(xs = value)
    }
}

/** Breakpoint reference: window width or container width (custom [GridBreakpoints] usually use container width). */
enum class GridBreakpointsReference {
    WindowSize,
    ContainerSize,
}

/**
 * Custom width tier thresholds (dp), using the same rules as [resolveGridBreakpoint].
 *
 * Example: `GridBreakpoints(thresholds = listOf(320f, 600f, 840f, 1440f, 1920f))`
 */
@Immutable
data class GridBreakpoints(
    val thresholds: List<Float>,
    val reference: GridBreakpointsReference = GridBreakpointsReference.WindowSize,
) {
    private val sanitized: List<Float> by lazy {
        sanitizeGridThresholds(thresholds, DEFAULT_GRID_BREAKPOINT_THRESHOLDS)
    }

    fun resolve(widthDp: Float): GridBreakpoint = resolveGridBreakpoint(widthDp, sanitized)
}

/** Grid row direction. */
enum class GridRowDirection {
    Row,
    RowReverse,
}

/** Main-axis alignment (horizontal within a row). */
enum class GridFlexAlign {
    Start,
    Center,
    End,
    SpaceBetween,
    SpaceAround,
    SpaceEvenly,
}

/** Cross-axis (vertical within a row) alignment. */
enum class GridVerticalAlign {
    Start,
    Center,
    End,
    Stretch,
}

/** Column gap / row gap; fixed or responsive via [GridRowSizeOption]. */
@Immutable
data class GridGutter(
    val x: Dp = 0.dp,
    val y: Dp = 0.dp,
    val xOption: GridRowSizeOption? = null,
    val yOption: GridRowSizeOption? = null,
) {
    fun getX(breakpoint: GridBreakpoint): Dp = xOption?.valueFor(breakpoint) ?: x

    fun getY(breakpoint: GridBreakpoint): Dp = yOption?.valueFor(breakpoint) ?: y

    companion object {
        fun uniform(value: Dp) = GridGutter(x = value, y = value)

        fun uniformResponsive(option: GridRowSizeOption) =
            GridGutter(xOption = option, yOption = option)
    }
}

/**
 * Fluid grid row container: span, offset, order, and nesting come from child modifiers;
 * breakpoints align with [BreakpointManager] / [WidthBreakpoint], with optional custom [GridBreakpoints].
 */
@Composable
fun GridRow(
    modifier: Modifier = Modifier,
    columns: GridColumns = GridColumns(),
    verticalAlign: GridVerticalAlign = GridVerticalAlign.Start,
    justifyContent: GridFlexAlign = GridFlexAlign.Start,
    direction: GridRowDirection = GridRowDirection.Row,
    gutter: Dp? = null,
    rowGap: Dp? = null,
    gutterOption: GridGutter? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    breakpoints: GridBreakpoints? = null,
    onBreakpointChange: ((breakpoint: GridBreakpoint) -> Unit)? = null,
    content: @Composable GridRowScope.() -> Unit,
) {
    GridRowImplTyped(
        modifier = modifier,
        columns = columns,
        verticalAlign = verticalAlign,
        justifyContent = justifyContent,
        direction = direction,
        gutter = gutter,
        rowGap = rowGap,
        gutterOption = gutterOption,
        contentPadding = contentPadding,
        breakpoints = breakpoints,
        onBreakpointChange = onBreakpointChange,
        content = content,
    )
}

/** Shorthand [GridRow] overload with a fixed column count. */
@Composable
fun GridRow(
    modifier: Modifier = Modifier,
    columns: Int,
    verticalAlign: GridVerticalAlign = GridVerticalAlign.Start,
    justifyContent: GridFlexAlign = GridFlexAlign.Start,
    direction: GridRowDirection = GridRowDirection.Row,
    gutter: Dp? = null,
    rowGap: Dp? = null,
    gutterOption: GridGutter? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    breakpoints: GridBreakpoints? = null,
    onBreakpointChange: ((breakpoint: GridBreakpoint) -> Unit)? = null,
    content: @Composable GridRowScope.() -> Unit,
) {
    GridRow(
        modifier = modifier,
        columns = GridColumns.fromInt(columns),
        verticalAlign = verticalAlign,
        justifyContent = justifyContent,
        direction = direction,
        gutter = gutter,
        rowGap = rowGap,
        gutterOption = gutterOption,
        contentPadding = contentPadding,
        breakpoints = breakpoints,
        onBreakpointChange = onBreakpointChange,
        content = content,
    )
}

/**
 * Actual [GridRow] implementation entry: merges gutter params, subscribes to breakpoints, reads container width via
 * [BoxWithConstraints], then delegates to [GridRowLayoutImpl].
 */
@Composable
private fun GridRowImplTyped(
    modifier: Modifier,
    columns: GridColumns,
    verticalAlign: GridVerticalAlign,
    justifyContent: GridFlexAlign,
    direction: GridRowDirection,
    gutter: Dp?,
    rowGap: Dp?,
    gutterOption: GridGutter?,
    contentPadding: PaddingValues,
    breakpoints: GridBreakpoints?,
    onBreakpointChange: ((breakpoint: GridBreakpoint) -> Unit)?,
    content: @Composable GridRowScope.() -> Unit,
) {
    val (systemWidthBreakpoint, _) = rememberBreakpointState()

    val effectiveGutter =
        when {
            gutterOption != null -> gutterOption
            gutter != null || rowGap != null ->
                GridGutter(
                    x = gutter ?: 0.dp,
                    y = rowGap ?: 0.dp,
                )
            else -> GridGutter(x = 0.dp, y = 0.dp)
        }

    // BoxWithConstraints exposes parent maxWidth/maxHeight in dp during composition, ideal for responsive grids.
    BoxWithConstraints(modifier = modifier.padding(contentPadding)) {
        val containerWidthDp = maxWidth.value

        // Reference width: window vs row container decides the active GridBreakpoint tier.
        val referenceWidthDp =
            when {
                breakpoints == null -> BreakpointManager.getWindowWidthDp()
                breakpoints.reference == GridBreakpointsReference.ContainerSize -> containerWidthDp
                else -> BreakpointManager.getWindowWidthDp().takeIf { it > 0f } ?: containerWidthDp
            }

        val currentBreakpoint =
            if (breakpoints != null) {
                val w =
                    when (breakpoints.reference) {
                        GridBreakpointsReference.ContainerSize -> containerWidthDp
                        GridBreakpointsReference.WindowSize -> referenceWidthDp
                    }
                breakpoints.resolve(w)
            } else {
                systemWidthBreakpoint.toGridBreakpoint(referenceWidthDp)
            }

        val previousBreakpoint = remember { mutableStateOf<GridBreakpoint?>(null) }
        SideEffect {
            if (previousBreakpoint.value != currentBreakpoint) {
                previousBreakpoint.value = currentBreakpoint
                onBreakpointChange?.invoke(currentBreakpoint)
            }
        }

        GridRowLayoutImpl(
            columns = columns,
            verticalAlign = verticalAlign,
            justifyContent = justifyContent,
            direction = direction,
            gutter = effectiveGutter,
            currentBreakpoint = currentBreakpoint,
            content = content,
        )
    }
}

/**
 * Custom [Layout] implementing twelve-column fluid placement (wrap, offset, order, justifyContent, vertical align).
 */
@Composable
private fun GridRowLayoutImpl(
    columns: GridColumns,
    verticalAlign: GridVerticalAlign,
    justifyContent: GridFlexAlign,
    direction: GridRowDirection,
    gutter: GridGutter,
    currentBreakpoint: GridBreakpoint,
    content: @Composable GridRowScope.() -> Unit,
) {
    /**
     * Core GridRow layout logic.
     *
     * Uses a composable scope (for GridCol DSL), then within Layout computes each child's span/offset/order,
     * measures, and places them for responsive multi-column grid rows.
     */
    val scope =
        remember(verticalAlign, currentBreakpoint) {
            GridRowScopeImpl(
                defaultVerticalAlign = verticalAlign,
                currentBreakpoint = currentBreakpoint,
            )
        }

    val effectiveColumns = columns.valueFor(currentBreakpoint)

    val gutterX = gutter.getX(currentBreakpoint)
    val gutterY = gutter.getY(currentBreakpoint)

    // Layout: custom measure/place; content lambda composes children, measure lambda receives each Measurable.
    Layout(content = { scope.content() }) { measurables, constraints ->
        val maxWidth = constraints.maxWidth
        if (measurables.isEmpty()) {
            return@Layout layout(width = constraints.minWidth, height = constraints.minHeight) {}
        }

        val gutterPx = gutterX.roundToPx().coerceAtLeast(0)
        val totalGutter = gutterPx * (effectiveColumns - 1).coerceAtLeast(0)
        val columnWidth =
            if (effectiveColumns > 0) {
                ((maxWidth - totalGutter) / effectiveColumns).coerceAtLeast(1)
            } else {
                1
            }
        val rowGapPx = gutterY.roundToPx().coerceAtLeast(0)

        fun spanItemWidth(span: Int): Int {
            val guttersInItem = (span - 1).coerceAtLeast(0) * gutterPx
            return (span * columnWidth + guttersInItem).coerceAtLeast(0)
        }

        // ① Resolve span/offset/order; span=0 skips layout (content already omitted at composition time).
        val pendingItems =
            measurables.mapIndexedNotNull { index, measurable ->
                val gridParentData = measurable.parentData as? GridParentData ?: GridParentData()
                val spanConfig = gridParentData.span ?: GridSpan()
                val span = spanConfig.valueFor(currentBreakpoint).coerceIn(0, effectiveColumns)
                if (span == 0) return@mapIndexedNotNull null

                val offset =
                    (gridParentData.offset ?: GridOffset()).valueFor(currentBreakpoint).coerceAtLeast(0)
                val orderConfig = gridParentData.order ?: GridOrder()
                val order = orderConfig.valueFor(currentBreakpoint)

                PendingGridItem(
                    index = index,
                    measurable = measurable,
                    span = span,
                    offset = offset,
                    widthForItem = spanItemWidth(span),
                    verticalAlign = gridParentData.verticalAlign ?: verticalAlign,
                    order = order,
                    orderConfigured = orderConfig.isConfigured(),
                )
            }

        // ② Unconfigured order first, then ascending order; ties break by composition index.
        val placeables =
            pendingItems.sortedWith(
                compareBy<PendingGridItem> { it.orderConfigured }
                    .thenBy { it.order }
                    .thenBy { it.index },
            )

        // ③ Fluid wrap: fill logical columns left to right; offset empties columns first; flush row when span overflows.
        val rows = mutableListOf<GridRowInfo>()
        var currentRowItems = mutableListOf<PendingGridItem>()
        var currentColumn = 0
        var gutterXCount = 0

        fun flushRow() {
            if (currentRowItems.isNotEmpty()) {
                rows += GridRowInfo(
                    items = measureRowItems(currentRowItems, constraints),
                    gutterXCount = gutterXCount,
                )
                currentRowItems = mutableListOf()
                currentColumn = 0
                gutterXCount = 0
            }
        }

        placeables.forEach { item ->
            var remainingOffset = item.offset

            // While offset remains, empty leading columns.
            while (remainingOffset > 0) {
                // Columns still available on the current row.
                val availableColumns = effectiveColumns - currentColumn

                // Offset exceeds remaining columns and the row already has items: wrap to the next row.
                if (remainingOffset >= availableColumns && currentRowItems.isNotEmpty()) {
                    flushRow() // Finalize the current row before starting the next.
                    remainingOffset -= availableColumns // Subtract columns emptied on this row.
                } else {
                    // Offset fits on this row: advance the column cursor.
                    currentColumn += remainingOffset
                    // After prior items, offset columns need gutter spacing.
                    if (currentColumn > 0 && currentRowItems.isNotEmpty()) {
                        gutterXCount++
                    }
                    remainingOffset = 0 // Offset fully consumed.
                }
            }

            val itemStartColumn = currentColumn
            val itemEndColumn = itemStartColumn + item.span

            // Span would overflow the row and the row already has items: flush, then place on a new row.
            if (itemEndColumn > effectiveColumns && currentRowItems.isNotEmpty()) {
                flushRow() // Finalize the current row first.
                currentRowItems += item.copy(startColumn = 0)
                currentColumn = item.span
            } else {
                currentRowItems += item.copy(startColumn = itemStartColumn)
                currentColumn = itemEndColumn
                // Add gutter between items after the first one.
                if (currentRowItems.size > 1) {
                    gutterXCount++
                }
            }
        }
        flushRow()

        val totalHeight =
            rows.sumOf { it.height } + rowGapPx * (rows.size - 1).coerceAtLeast(0)

        // ④ Placement: per row, compute main-axis start and extra spacing from justifyContent; cross-axis uses verticalAlign.
        layout(width = maxWidth, height = totalHeight) {
            var currentY = 0

            rows.forEach { row ->
                val rowHeight = row.height
                val availableRowWidth = maxWidth - row.gutterXCount * gutterPx

                val rowContentWidth =
                    row.items.sumOf { item ->
                        proportionalSpanWidth(availableRowWidth, item.span, effectiveColumns, gutterPx)
                    }

                // Main-axis alignment: row start offset within the container.
                val startOffset =
                    when (justifyContent) {
                        GridFlexAlign.Start -> 0 // Align to start
                        GridFlexAlign.Center -> (maxWidth - rowContentWidth) / 2 // Center
                        GridFlexAlign.End -> maxWidth - rowContentWidth // Align to end
                        // Space* modes start at 0; extraSpacing distributes gaps.
                        GridFlexAlign.SpaceBetween -> 0
                        GridFlexAlign.SpaceAround -> 0
                        GridFlexAlign.SpaceEvenly -> 0
                    }

                // Space* modes distribute or evenly split remaining width (extraSpacing is 0 otherwise).
                val extraSpacing =
                    when {
                        row.items.size <= 1 -> 0 // No distribution needed for a single item
                        justifyContent == GridFlexAlign.SpaceBetween ->
                            (maxWidth - rowContentWidth) / (row.items.size - 1)
                        justifyContent == GridFlexAlign.SpaceAround ->
                            (maxWidth - rowContentWidth) / row.items.size
                        justifyContent == GridFlexAlign.SpaceEvenly ->
                            (maxWidth - rowContentWidth) / (row.items.size + 1)
                        else -> 0
                    }

                // Initial currentX depends on alignment mode and leading space distribution.
                var currentX =
                    when (justifyContent) {
                        GridFlexAlign.SpaceAround -> extraSpacing / 2 // Half gap on each side
                        GridFlexAlign.SpaceEvenly -> extraSpacing     // Leading gap first
                        else -> startOffset
                    }

                // Reverse item order for RowReverse.
                val itemsToPlace =
                    if (direction == GridRowDirection.RowReverse) {
                        row.items.reversed()
                    } else {
                        row.items
                    }

                // RowReverse without space distribution: mirror from the right edge like Row, using proportionalSpanWidth.
                val rowRightPx =
                    if (direction == GridRowDirection.RowReverse) {
                        row.items.maxOf { item ->
                            item.startColumn * (columnWidth + gutterPx) +
                                proportionalSpanWidth(
                                    availableRowWidth,
                                    item.span,
                                    effectiveColumns,
                                    gutterPx,
                                )
                        }
                    } else {
                        0
                    }

                itemsToPlace.forEach { item ->
                    val slotLeftPx = item.startColumn * (columnWidth + gutterPx)

                    val itemWidth =
                        proportionalSpanWidth(
                            availableRowWidth,
                            item.span,
                            effectiveColumns,
                            gutterPx,
                        )

                    // Space* modes use currentX; otherwise placement follows column index and start offset.
                    val spaced =
                        justifyContent == GridFlexAlign.SpaceBetween ||
                                justifyContent == GridFlexAlign.SpaceAround ||
                                justifyContent == GridFlexAlign.SpaceEvenly

                    val x =
                        when {
                            spaced -> currentX.toInt()
                            direction == GridRowDirection.RowReverse ->
                                startOffset + rowRightPx - slotLeftPx - itemWidth
                            else -> slotLeftPx + startOffset
                        }

                    // Cross-axis alignment within the row.
                    val y =
                        when (item.verticalAlign) {
                            GridVerticalAlign.Start -> currentY // Top
                            GridVerticalAlign.Center ->
                                currentY + (rowHeight - item.placeable.height) / 2 // Center vertically
                            GridVerticalAlign.End ->
                                currentY + (rowHeight - item.placeable.height) // Bottom
                            GridVerticalAlign.Stretch -> currentY // Stretch handled during measure
                        }

                    // Place the item.
                    item.placeable.placeRelative(x, y)

                    // In space-distribution modes, advance by item width plus extra spacing.
                    if (spaced) {
                        currentX += itemWidth + extraSpacing
                    }
                }

                // Advance to the next row (row height plus row gap).
                currentY += rowHeight + rowGapPx
            }
        }
    }
}

/**
 * [GridRow] DSL scope: child composables call [GridCol] here to attach span/offset via [ParentDataModifier].
 *
 * **ParentData note:** children attach parent-readable metadata via modifier; the parent `Layout` reads it back with
 * `measurable.parentData as? GridParentData` to learn span and offset.
 */
interface GridRowScope {
    @Composable
    fun GridCol(
        modifier: Modifier = Modifier,
        span: Any = 1,
        offset: Any = 0,
        verticalAlign: GridVerticalAlign? = null,
        alignSelf: GridVerticalAlign? = null,
        order: Any = 0,
        content: @Composable BoxScope.() -> Unit,
    )
}

/**
 * [GridRowScope] implementation: supplies [ParentDataModifier] for each [GridCol], injecting span, offset, order,
 * and cell alignment so users can declare responsive grid children inside a [GridRow] content block.
 */
private class GridRowScopeImpl(
    val defaultVerticalAlign: GridVerticalAlign,
    val currentBreakpoint: GridBreakpoint,
) : GridRowScope {
    @Composable
    override fun GridCol(
        modifier: Modifier,
        span: Any,
        offset: Any,
        verticalAlign: GridVerticalAlign?,
        alignSelf: GridVerticalAlign?,
        order: Any,
        content: @Composable BoxScope.() -> Unit,
    ) {
        val effectiveSpan =
            when (span) {
                is Int -> GridSpan.fromInt(span)
                is GridSpan -> span
                else -> GridSpan()
            }

        if (effectiveSpan.valueFor(currentBreakpoint) == 0) {
            return
        }

        val effectiveOffset =
            when (offset) {
                is Int -> GridOffset.fromInt(offset)
                is GridOffset -> offset
                else -> GridOffset()
            }

        val effectiveOrder =
            when (order) {
                is Int -> GridOrder.fromInt(order)
                is GridOrder -> order
                else -> GridOrder()
            }

        val effectiveAlign = alignSelf ?: verticalAlign ?: defaultVerticalAlign

        val colModifier =
            modifier
                .gridParentData(
                    span = effectiveSpan,
                    offset = effectiveOffset,
                    verticalAlign = effectiveAlign,
                    order = effectiveOrder,
                )
                .then(
                    if (effectiveAlign == GridVerticalAlign.Stretch) {
                        Modifier.fillMaxHeight()
                    } else {
                        Modifier
                    },
                )

        Box(modifier = colModifier) {
            if (effectiveAlign == GridVerticalAlign.Stretch) {
                // Matches Row CrossAxisAlignment.Stretch: fill row height so backgrounds/borders cover the cell.
                Box(Modifier.fillMaxSize()) {
                    content()
                }
            } else {
                content()
            }
        }
    }
}

/**
 * Per-row measurement: each [Measurable] is [androidx.compose.ui.layout.Measurable.measure]d at most once.
 *
 * 1. Non-[GridVerticalAlign.Stretch] children measure loosely first to determine row height;
 * 2. Stretch children remeasure at fixed row height (not measured before);
 * 3. If every child is Stretch, each measures loosely once and row height is the maximum.
 */
private fun measureRowItems(
    pending: List<PendingGridItem>,
    constraints: androidx.compose.ui.unit.Constraints,
): List<MeasuredGridItem> {
    if (pending.isEmpty()) return emptyList()

    val placeables = LinkedHashMap<Int, androidx.compose.ui.layout.Placeable>()
    var rowHeight = 0

    pending.forEach { item ->
        if (item.verticalAlign == GridVerticalAlign.Stretch) return@forEach
        val placeable =
            item.measurable.measure(
                item.widthConstraints(constraints, minHeight = 0, maxHeight = constraints.maxHeight),
            )
        placeables[item.index] = placeable
        rowHeight = maxOf(rowHeight, placeable.height)
    }

    pending.forEach { item ->
        if (item.verticalAlign != GridVerticalAlign.Stretch) return@forEach
        val fixedRowHeight = rowHeight
        val placeable =
            if (fixedRowHeight > 0) {
                item.measurable.measure(
                    item.widthConstraints(
                        constraints,
                        minHeight = fixedRowHeight,
                        maxHeight = fixedRowHeight,
                    ),
                )
            } else {
                item.measurable.measure(
                    item.widthConstraints(constraints, minHeight = 0, maxHeight = constraints.maxHeight),
                )
            }
        placeables[item.index] = placeable
        rowHeight = maxOf(rowHeight, placeable.height)
    }

    return pending.map { placeables.getValue(it.index).let(it::toMeasured) }
}

private fun PendingGridItem.widthConstraints(
    parentConstraints: androidx.compose.ui.unit.Constraints,
    minHeight: Int,
    maxHeight: Int,
): androidx.compose.ui.unit.Constraints =
    parentConstraints.copy(
        minWidth = 0,
        maxWidth = widthForItem,
        minHeight = minHeight,
        maxHeight = maxHeight,
    )

private fun PendingGridItem.toMeasured(
    placeable: androidx.compose.ui.layout.Placeable,
): MeasuredGridItem =
    MeasuredGridItem(
        index = index,
        span = span,
        offset = offset,
        startColumn = startColumn,
        width = widthForItem,
        placeable = placeable,
        verticalAlign = verticalAlign,
        order = order,
        orderConfigured = orderConfigured,
    )

private data class PendingGridItem(
    val index: Int,
    val measurable: Measurable,
    val span: Int,
    val offset: Int,
    val startColumn: Int = 0,
    val widthForItem: Int,
    val verticalAlign: GridVerticalAlign,
    val order: Int,
    val orderConfigured: Boolean,
)

private data class GridParentData(
    val span: GridSpan? = null,
    val offset: GridOffset? = null,
    val verticalAlign: GridVerticalAlign? = null,
    val order: GridOrder? = null,
)

private data class GridRowInfo(
    val items: List<MeasuredGridItem>,
    val gutterXCount: Int = 0,
) {
    val height: Int = items.maxOfOrNull { it.placeable.height } ?: 0
}

private data class MeasuredGridItem(
    val index: Int,
    val span: Int,
    val offset: Int,
    val startColumn: Int,
    val width: Int,
    val placeable: androidx.compose.ui.layout.Placeable,
    val verticalAlign: GridVerticalAlign,
    val order: Int,
    val orderConfigured: Boolean,
)

/**
 * Writes grid params into parent measurable parentData; merge preserves existing fields so chained modifiers do not drop data.
 */
private class GridParentDataModifier(
    val span: GridSpan,
    val offset: GridOffset,
    val verticalAlign: GridVerticalAlign,
    val order: GridOrder,
) : ParentDataModifier {
    override fun Density.modifyParentData(parentData: Any?): Any =
        (parentData as? GridParentData ?: GridParentData()).copy(
            span = span,
            offset = offset,
            verticalAlign = verticalAlign,
            order = order,
        )
}

/** Public chaining API: `modifier.gridParentData(...)` is `then(GridParentDataModifier(...))`. */
private fun Modifier.gridParentData(
    span: GridSpan,
    offset: GridOffset,
    verticalAlign: GridVerticalAlign,
    order: GridOrder,
): Modifier =
    this.then(
        GridParentDataModifier(
            span = span,
            offset = offset,
            verticalAlign = verticalAlign,
            order = order,
        ),
    )

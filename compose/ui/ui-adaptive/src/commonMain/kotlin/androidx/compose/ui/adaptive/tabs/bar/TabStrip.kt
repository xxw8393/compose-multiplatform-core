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
/** Tab bar strip layout: fixed, scrollable, vertical, and grid-aligned modes. */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.adaptive.tabs.TabItem
import androidx.compose.ui.adaptive.tabs.model.LayoutStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun TabStrip(
    tabs: List<TabItem>,
    selectedIndex: Int,
    vertical: Boolean,
    resolved: ResolvedTabBarParams,
    fadingEdge: Boolean,
    modifier: Modifier = Modifier,
    onTabBarClick: ((Int) -> Unit)? = null,
    onTabSelected: (Int) -> Unit,
) {
    val scrollH = rememberScrollState()
    val scrollV = rememberScrollState()

    @Composable
    fun StripCore(stripModifier: Modifier, stripWidth: Dp) {
        val scrollModifier =
            stripModifier.tabStripFadingEdge(
                enabled = fadingEdge && resolved.barMode == TabBarMode.Scrollable,
                vertical = vertical,
                backgroundColor = resolved.barBackgroundColor,
            )

        @Composable
        fun tabCell(index: Int, tabBarModifier: Modifier) {
            val selected = index == selectedIndex
            val cellModifier =
                if (selected && tabs[index].tabBar is TitleTabBarStyle) {
                    Modifier.background(Color(0x22000000))
                } else {
                    Modifier
                }

            val cellPadding =
                if (vertical) {
                    PaddingValues(horizontal = 2.dp, vertical = 6.dp)
                } else {
                    PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                }
            Box(modifier = cellModifier.padding(cellPadding)) {
                tabs[index].tabBar.TabBarCell(
                    selected = selected,
                    vertical = vertical,
                    onClick = {
                        onTabBarClick?.invoke(index)
                        onTabSelected(index)
                    },
                    onFocus = { onTabSelected(index) },
                    modifier = tabBarModifier,
                )
            }
        }

        when {
            vertical && resolved.barMode == TabBarMode.Scrollable -> {
                VerticalScrollableTabStrip(
                    stripModifier = scrollModifier.focusGroup(),
                    tabs = tabs,
                    selectedIndex = selectedIndex,
                    scrollState = scrollV,
                    tabCell = { index, mod -> tabCell(index, mod) },
                )
            }
            vertical -> {
                val fixedTabModifier = Modifier.fillMaxWidth()
                Column(
                    modifier = scrollModifier.focusGroup(),
                    verticalArrangement = Arrangement.Top,
                ) {
                    tabs.indices.forEach { index -> tabCell(index, fixedTabModifier) }
                }
            }
            resolved.barMode == TabBarMode.Scrollable -> {
                val scrollOpts = resolved.scrollableBarModeOptions
                val margin = scrollOpts?.margin ?: 0.dp
                val availableWidth = (stripWidth - margin * 2).coerceAtLeast(0.dp)
                HorizontalScrollableTabStrip(
                    stripModifier = scrollModifier,
                    availableWidth = availableWidth,
                    tabs = tabs,
                    selectedIndex = selectedIndex,
                    scrollState = scrollH,
                    margin = margin,
                    layoutStyle =
                        scrollOpts?.nonScrollableLayoutStyle ?: LayoutStyle.ALWAYS_CENTER,
                    tabCell = { index, mod -> tabCell(index, mod) },
                )
            }
            else -> {
                val fixedTabModifier = Modifier.fillMaxWidth().fillMaxHeight()
                val horizontalAlign = resolved.effectiveBarGridAlign ?: Alignment.CenterHorizontally
                CompositionLocalProvider(LocalTabBarFillCellWidth provides true) {
                    Box(
                        modifier = scrollModifier.fillMaxWidth(),
                        contentAlignment = horizontalAlign + Alignment.Top,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().wrapContentHeight().focusGroup(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            tabs.indices.forEach { index ->
                                Box(
                                    modifier = Modifier.weight(1f),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    tabCell(index, fixedTabModifier)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val stripConstraintsModifier =
        if (vertical) {
            Modifier.width(resolved.effectiveBarWidth).fillMaxHeight()
        } else {
            Modifier.fillMaxWidth()
        }

    @Composable
    fun TabStripContainer(
        containerModifier: Modifier,
        content: @Composable () -> Unit,
    ) {
        Box(modifier = containerModifier) {
            Box(Modifier.fillMaxSize().tabStripBarBackground(resolved))
            content()
        }
    }

    @Composable
    fun TabStripConstraintsBox(constraintsModifier: Modifier) {
        BoxWithConstraints(modifier = constraintsModifier) {
            val gridOptions = resolved.effectiveBarGridColumn
            val stripSizeModifier =
                Modifier
                    .then(
                        when {
                            vertical ->
                                Modifier
                                    .width(resolved.effectiveBarWidth)
                                    .fillMaxHeight()
                            resolved.effectiveBarHeight > 0.dp ->
                                Modifier
                                    .fillMaxWidth()
                                    .height(resolved.effectiveBarHeight)
                            else ->
                                Modifier
                                    .fillMaxWidth()
                                    .wrapContentHeight()
                        },
                    )
                    .padding(
                        start = resolved.barGridMarginStart,
                        end = resolved.barGridMarginEnd,
                    )

            val precomputedWidth = resolved.barGridStripWidth
            if (
                !vertical &&
                precomputedWidth != null &&
                precomputedWidth > 0.dp &&
                resolved.effectiveBarGridAlign != null
            ) {
                val align =
                    when (resolved.effectiveBarGridAlign) {
                        Alignment.Start -> Alignment.CenterStart
                        Alignment.End -> Alignment.CenterEnd
                        else -> Alignment.Center
                    }
                Box(
                    modifier = stripSizeModifier.fillMaxWidth(),
                    contentAlignment = align,
                ) {
                    TabStripContainer(Modifier.width(precomputedWidth)) {
                        StripCore(Modifier, precomputedWidth)
                    }
                }
            } else if (
                !vertical &&
                gridOptions != null &&
                resolved.effectiveBarGridAlign != null
            ) {
                val columnCount = gridOptions.resolveColumnCount(maxWidth.value)
                if (columnCount > 0) {
                    val span = gridOptions.columnSpan
                    val gridWidth = gridOptions.stripWidth(maxWidth, columnCount, span)
                    val align =
                        when (resolved.effectiveBarGridAlign) {
                            Alignment.Start -> Alignment.CenterStart
                            Alignment.End -> Alignment.CenterEnd
                            else -> Alignment.Center
                        }
                    Box(
                        modifier = stripSizeModifier.fillMaxWidth(),
                        contentAlignment = align,
                    ) {
                        TabStripContainer(Modifier.width(gridWidth)) {
                            StripCore(Modifier, gridWidth)
                        }
                    }
                } else {
                    TabStripContainer(stripSizeModifier) { StripCore(Modifier, maxWidth) }
                }
            } else {
                TabStripContainer(stripSizeModifier) { StripCore(Modifier, maxWidth) }
            }
        }
    }

    if (vertical) {
        Row(modifier = modifier.fillMaxHeight()) {
            TabStripConstraintsBox(stripConstraintsModifier)
            resolved.divider?.let { style ->
                TabsBarDivider(style = style, vertical = true)
            }
        }
    } else {
        Column(modifier = modifier) {
            TabStripConstraintsBox(stripConstraintsModifier)
            resolved.divider?.let { style ->
                TabsBarDivider(style = style, vertical = false)
            }
        }
    }
}

@Composable
private fun HorizontalScrollableTabStrip(
    stripModifier: Modifier,
    availableWidth: Dp,
    tabs: List<TabItem>,
    selectedIndex: Int,
    scrollState: ScrollState,
    margin: Dp,
    layoutStyle: LayoutStyle,
    tabCell: @Composable (index: Int, tabBarModifier: Modifier) -> Unit,
) {
    val wrapTabModifier = Modifier.wrapContentWidth().wrapContentHeight()
    val fillTabModifier = Modifier.fillMaxWidth().wrapContentHeight()
    val remeasureKey =
        remember(tabs) {
            tabs.joinToString(separator = "|") { item ->
                val label =
                    when (val bar = item.tabBar) {
                        is SubTabBarStyle -> bar.text
                        else -> item.key.toString()
                    }
                "$label"
            }
        }

    val contentWidth =
        rememberHorizontalTabRowContentWidth(
            tabCount = tabs.size,
            remeasureKey = remeasureKey,
        ) { index ->
            CompositionLocalProvider(LocalTabBarFillCellWidth provides false) {
                tabCell(index, wrapTabModifier)
            }
        }
    val overflows = tabs.isNotEmpty() && availableWidth > 0.dp && contentWidth > availableWidth
    val marginModifier =
        if (margin > 0.dp) {
            Modifier.padding(horizontal = margin)
        } else {
            Modifier
        }
    val tabOffsets = remember { mutableStateMapOf<Int, Int>() }
    val tabWidths = remember { mutableStateMapOf<Int, Int>() }

    LaunchedEffect(selectedIndex, overflows, tabOffsets[selectedIndex], tabWidths[selectedIndex]) {
        if (!overflows || tabs.isEmpty()) return@LaunchedEffect
        delay(50)
        val left = tabOffsets[selectedIndex] ?: return@LaunchedEffect
        val width = tabWidths[selectedIndex] ?: return@LaunchedEffect
        val target =
            tabStripScrollTarget(
                offset = left,
                size = width,
                viewportSize = scrollState.viewportSize,
                maxScroll = scrollState.maxValue,
            )
        scrollState.animateScrollTo(target)
    }

    Box(modifier = stripModifier.fillMaxWidth().wrapContentHeight()) {
        when {
            !overflows && layoutStyle == LayoutStyle.ALWAYS_AVERAGE_SPLIT -> {
                CompositionLocalProvider(LocalTabBarFillCellWidth provides true) {
                    Row(
                        modifier = Modifier.fillMaxWidth().then(marginModifier).wrapContentHeight(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        tabs.indices.forEach { index ->
                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.Center,
                            ) {
                                tabCell(index, fillTabModifier)
                            }
                        }
                    }
                }
            }
            !overflows && layoutStyle == LayoutStyle.ALWAYS_CENTER -> {
                CompositionLocalProvider(LocalTabBarFillCellWidth provides false) {
                    Box(
                        modifier = Modifier.fillMaxWidth().then(marginModifier).wrapContentHeight(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            modifier = Modifier.wrapContentWidth().wrapContentHeight(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            tabs.indices.forEach { index ->
                                tabCell(index, wrapTabModifier)
                            }
                        }
                    }
                }
            }
            else -> {
                CompositionLocalProvider(LocalTabBarFillCellWidth provides false) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .wrapContentHeight()
                                .then(marginModifier)
                                .horizontalScroll(scrollState)
                                .focusGroup(),
                    ) {
                        Row(
                            modifier = Modifier.wrapContentWidth().wrapContentHeight(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            tabs.indices.forEach { index ->
                                Box(
                                    modifier =
                                        Modifier.onGloballyPositioned { coordinates ->
                                            tabOffsets[index] = coordinates.positionInParent().x.toInt()
                                            tabWidths[index] = coordinates.size.width
                                        },
                                ) {
                                    tabCell(index, wrapTabModifier)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VerticalScrollableTabStrip(
    stripModifier: Modifier,
    tabs: List<TabItem>,
    selectedIndex: Int,
    scrollState: ScrollState,
    tabCell: @Composable (index: Int, tabBarModifier: Modifier) -> Unit,
) {
    val scrollableTabModifier = Modifier.fillMaxWidth().wrapContentHeight()
    val tabOffsets = remember { mutableStateMapOf<Int, Int>() }
    val tabHeights = remember { mutableStateMapOf<Int, Int>() }

    LaunchedEffect(selectedIndex, tabOffsets[selectedIndex], tabHeights[selectedIndex]) {
        if (tabs.isEmpty()) return@LaunchedEffect
        delay(50)
        val top = tabOffsets[selectedIndex] ?: return@LaunchedEffect
        val height = tabHeights[selectedIndex] ?: return@LaunchedEffect
        val target =
            tabStripScrollTarget(
                offset = top,
                size = height,
                viewportSize = scrollState.viewportSize,
                maxScroll = scrollState.maxValue,
            )
        scrollState.animateScrollTo(target)
    }

    Column(
        modifier = stripModifier.verticalScroll(scrollState),
        verticalArrangement = Arrangement.Top,
    ) {
        tabs.indices.forEach { index ->
            Box(
                modifier =
                    Modifier.onGloballyPositioned { coordinates ->
                        tabOffsets[index] = coordinates.positionInParent().y.toInt()
                        tabHeights[index] = coordinates.size.height
                    },
            ) {
                tabCell(index, scrollableTabModifier)
            }
        }
    }
}

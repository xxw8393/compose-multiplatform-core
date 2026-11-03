/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.kruth.assertThat
import kotlin.test.Test

class SplitRatioUtilsTest {

    // region clampSplitRatio

    @Test
    fun clampSplitRatio_belowMin_returnsMin() {
        assertThat(clampSplitRatio(0.0f)).isEqualTo(SplitModeConfig.MIN_SPLIT_RATIO)
        assertThat(clampSplitRatio(0.1f)).isEqualTo(SplitModeConfig.MIN_SPLIT_RATIO)
    }

    @Test
    fun clampSplitRatio_aboveMax_returnsMax() {
        assertThat(clampSplitRatio(1.0f)).isEqualTo(SplitModeConfig.MAX_SPLIT_RATIO)
        assertThat(clampSplitRatio(0.9f)).isEqualTo(SplitModeConfig.MAX_SPLIT_RATIO)
    }

    @Test
    fun clampSplitRatio_withinRange_returnsInput() {
        assertThat(clampSplitRatio(SplitModeConfig.SPLIT_RATIO))
            .isEqualTo(SplitModeConfig.SPLIT_RATIO)
        assertThat(clampSplitRatio(SplitModeConfig.MIN_SPLIT_RATIO))
            .isEqualTo(SplitModeConfig.MIN_SPLIT_RATIO)
        assertThat(clampSplitRatio(SplitModeConfig.MAX_SPLIT_RATIO))
            .isEqualTo(SplitModeConfig.MAX_SPLIT_RATIO)
        assertThat(clampSplitRatio(0.4f)).isEqualTo(0.4f)
        assertThat(clampSplitRatio(0.6f)).isEqualTo(0.6f)
    }

    // endregion

    // region snapSplitRatio — exact matches

    @Test
    fun snapSplitRatio_atMin_returnsMin() {
        assertThat(snapSplitRatio(SplitModeConfig.MIN_SPLIT_RATIO))
            .isEqualTo(SplitModeConfig.MIN_SPLIT_RATIO)
    }

    @Test
    fun snapSplitRatio_atCenter_returnsCenter() {
        assertThat(snapSplitRatio(SplitModeConfig.SPLIT_RATIO))
            .isEqualTo(SplitModeConfig.SPLIT_RATIO)
    }

    @Test
    fun snapSplitRatio_atMax_returnsMax() {
        assertThat(snapSplitRatio(SplitModeConfig.MAX_SPLIT_RATIO))
            .isEqualTo(SplitModeConfig.MAX_SPLIT_RATIO)
    }

    // endregion

    // region snapSplitRatio — below range

    @Test
    fun snapSplitRatio_belowMin_snapsToMin() {
        assertThat(snapSplitRatio(0.0f)).isEqualTo(SplitModeConfig.MIN_SPLIT_RATIO)
        assertThat(snapSplitRatio(0.2f)).isEqualTo(SplitModeConfig.MIN_SPLIT_RATIO)
    }

    // endregion

    // region snapSplitRatio — above range

    @Test
    fun snapSplitRatio_aboveMax_snapsToMax() {
        assertThat(snapSplitRatio(1.0f)).isEqualTo(SplitModeConfig.MAX_SPLIT_RATIO)
        assertThat(snapSplitRatio(0.8f)).isEqualTo(SplitModeConfig.MAX_SPLIT_RATIO)
    }

    // endregion

    // region snapSplitRatio — between min and center

    @Test
    fun snapSplitRatio_closerToMinThanCenter_snapsToMin() {
        // 0.4f: |0.333 - 0.4| ≈ 0.067, |0.5 - 0.4| = 0.1 → closer to min
        assertThat(snapSplitRatio(0.4f)).isEqualTo(SplitModeConfig.MIN_SPLIT_RATIO)
    }

    @Test
    fun snapSplitRatio_closerToCenterThanMin_snapsToCenter() {
        // 0.45f: |0.333 - 0.45| ≈ 0.117, |0.5 - 0.45| = 0.05 → closer to center
        assertThat(snapSplitRatio(0.45f)).isEqualTo(SplitModeConfig.SPLIT_RATIO)
    }

    // endregion

    // region snapSplitRatio — between center and max

    @Test
    fun snapSplitRatio_closerToCenterThanMax_snapsToCenter() {
        // 0.55f: |0.5 - 0.55| = 0.05, |0.667 - 0.55| ≈ 0.117 → closer to center
        assertThat(snapSplitRatio(0.55f)).isEqualTo(SplitModeConfig.SPLIT_RATIO)
    }

    @Test
    fun snapSplitRatio_closerToMaxThanCenter_snapsToMax() {
        // 0.6f: |0.5 - 0.6| = 0.1, |0.667 - 0.6| ≈ 0.067 → closer to max
        assertThat(snapSplitRatio(0.6f)).isEqualTo(SplitModeConfig.MAX_SPLIT_RATIO)
    }

    // endregion

    // region snapSplitRatio — tie-breaking prefers center

    @Test
    fun snapSplitRatio_tieBetweenMinAndCenter_prefersCenter() {
        val midpoint = (SplitModeConfig.MIN_SPLIT_RATIO + SplitModeConfig.SPLIT_RATIO) / 2f
        assertThat(snapSplitRatio(midpoint)).isEqualTo(SplitModeConfig.SPLIT_RATIO)
    }

    @Test
    fun snapSplitRatio_tieBetweenCenterAndMax_prefersCenter() {
        val midpoint = (SplitModeConfig.SPLIT_RATIO + SplitModeConfig.MAX_SPLIT_RATIO) / 2f
        assertThat(snapSplitRatio(midpoint)).isEqualTo(SplitModeConfig.SPLIT_RATIO)
    }

    // endregion
}

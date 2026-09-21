/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.mediaquery

// Length unit for width/height media features. Defaults to DP when unrecognized.
enum class LengthUnit {

    VP,
    DP,
    PX,
    PT;

    companion object {
        fun fromString(unit: String?): LengthUnit {
            return when (unit?.lowercase()) {
                "vp" -> VP
                "dp" -> DP
                "px" -> PX
                "pt" -> PT
                else -> DP
            }
        }
    }
}

// Resolution unit for resolution media features. Defaults to DPPX when unrecognized.
enum class ResolutionUnit {

    DPI,
    DPCM,
    DPPX;

    companion object {
        fun fromString(unit: String?): ResolutionUnit {
            return when (unit?.lowercase()) {
                "dpi" -> DPI
                "dpcm" -> DPCM
                "dppx" -> DPPX
                else -> DPPX
            }
        }
    }
}

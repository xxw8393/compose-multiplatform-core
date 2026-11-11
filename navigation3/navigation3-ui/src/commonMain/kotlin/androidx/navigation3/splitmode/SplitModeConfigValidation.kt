/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

/**
 * Result of validating raw split-mode config field values.
 *
 * Kept in commonMain (next to the public [SplitModeConfigLoader] declaration) so the
 * loader's platform bridge can return it; the actual parsing/validation implementation
 * lives in the HarmonyOS source set.
 */
internal data class ValidationResult(
    val config: SplitModeConfig?,
    val warnings: List<String>,
    val errors: List<String>,
)

/** Clamps a split ratio into the supported [SplitModeConfig.MIN_SPLIT_RATIO]..[SplitModeConfig.MAX_SPLIT_RATIO] range. */
internal fun clampSplitRatio(ratio: Float): Float =
    ratio.coerceIn(SplitModeConfig.MIN_SPLIT_RATIO, SplitModeConfig.MAX_SPLIT_RATIO)

/**
 * Snaps a preview ratio to the nearest confirmed stop (min / center 1:1 / max).
 * Iteration order deliberately makes an exact tie prefer the center 1:1 ratio.
 */
internal fun snapSplitRatio(ratio: Float): Float {
    val candidates =
        listOf(
            SplitModeConfig.MIN_SPLIT_RATIO,
            SplitModeConfig.SPLIT_RATIO,
            SplitModeConfig.MAX_SPLIT_RATIO,
        )
    // Iteration order deliberately makes an exact tie prefer the center 1:1 ratio.
    return candidates.minWithOrNull(
        compareBy<Float> { kotlin.math.abs(it - ratio) }
            .thenBy { kotlin.math.abs(it - SplitModeConfig.SPLIT_RATIO) }
    ) ?: SplitModeConfig.SPLIT_RATIO
}

/**
 * Parses and validates the raw `multi_device_config.json` content into a
 * [SplitModeConfig].
 *
 * The real parser/validator (JSON extraction + field validation) is a HarmonyOS-side
 * implementation. Other platforms never reach this path — their
 * [readConfigFileContent] returns null — and their actuals simply return null.
 */
internal expect fun parseAndValidateSplitModeConfig(jsonContent: String): SplitModeConfig?

/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.adaptive.mediaquery

/**
 * Abstract Syntax Tree nodes for media query conditions, produced by [MediaQueryParser].
 */
sealed class MediaCondition {
    /**
     * A single media feature test, e.g.:
     *   Feature("width", ">=", "600vp")
     *   Feature("orientation", ":", "landscape")
     *   Feature("dark-mode", ":", "true")
     */
    data class Feature(
        val name: String,
        val operator: String,
        val value: String
    ) : MediaCondition() {
        override fun toString(): String = "($name $operator $value)"
    }

    /** Logical AND of two conditions. */
    data class And(
        val left: MediaCondition,
        val right: MediaCondition
    ) : MediaCondition() {
        override fun toString(): String = "($left and $right)"
    }

    /** Logical OR of two conditions. */
    data class Or(
        val left: MediaCondition,
        val right: MediaCondition
    ) : MediaCondition() {
        override fun toString(): String = "($left or $right)"
    }

    /** Logical NOT of a condition. */
    data class Not(
        val condition: MediaCondition
    ) : MediaCondition() {
        override fun toString(): String = "not ($condition)"
    }
}

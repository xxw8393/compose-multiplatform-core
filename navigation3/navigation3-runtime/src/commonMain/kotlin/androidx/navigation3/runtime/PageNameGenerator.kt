/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.runtime

/**
 * Generates a stable page category name from [NavEntry.contentKey] for page rule matching.
 *
 * Examples:
 * - Home -> Home
 * - Detail(id=123) -> Detail
 * - com.example.LoginPage -> LoginPage
 * - Settings@a1b2c3 -> Settings
 */
public fun generatePageName(contentKey: Any): String {
    val raw = contentKey.toString().trim()
    val normalized = raw
        .substringBefore('(')
        .substringBefore('@')
        .substringAfterLast('.')
        .substringAfterLast('$')
        .trim()

    return if (normalized.isNotEmpty()) normalized else raw
}

/**
 * Generates the page category name for the current [NavEntry].
 */
public fun <T : Any> NavEntry<T>.pageName(): String = generatePageName(contentKey)

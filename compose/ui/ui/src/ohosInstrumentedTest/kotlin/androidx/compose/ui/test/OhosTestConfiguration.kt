/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.test

/**
 * Runtime test configuration for OHOS in-app tests.
 *
 * The launcher HAP is built per-renderer-backend, so all registered tests
 * are always eligible to run. Backend-specific tests (fusion/skia) are
 * registered with descriptive names but execute on whatever backend is
 * compiled into the current libkn.so.
 */
object OhosTestConfiguration {

    /**
     * Whether a test should run for the given backend requirement.
     * Always returns true — the launcher is built for a specific backend.
     */
    fun shouldRunForBackend(requiredBackend: String): Boolean = true
}

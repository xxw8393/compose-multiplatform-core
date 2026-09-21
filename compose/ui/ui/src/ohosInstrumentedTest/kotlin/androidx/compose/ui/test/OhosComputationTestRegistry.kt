/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

@file:Suppress("FunctionName")
@file:OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)

package androidx.compose.ui.test

import kotlin.experimental.ExperimentalNativeApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.pin

/**
 * Central test registry for OHOS instrumented tests.
 *
 * Equivalent to iOS's [SetupXCTest] + [NativeTestRunner] combined role:
 * - Collects test cases (like GeneratedSuites)
 * - Provides C-compatible exports for NAPI (like XCTestCaseWrapper)
 * - Runs tests and reports results
 *
 * The Hypium ArkTS test file calls these exports via NAPI to discover and run tests.
 */
object OhosComputationTestRegistry {

    private class RegisteredTest(
        val name: String,
        val suite: String,
        val requiredBackend: String,
        val block: OhosTestContext.() -> Unit
    )

    private val tests = mutableListOf<RegisteredTest>()
    private var lastError: String? = null
    private var initialized = false

    // Static buffer for C string returns (shared across calls, single-threaded use)
    private val stringBuffer = ByteArray(512)
    private val stringBufferPinned = stringBuffer.pin()

    fun register(
        name: String,
        suite: String,
        requiredBackend: String = "common",
        block: OhosTestContext.() -> Unit
    ) {
        tests.add(RegisteredTest(name, suite, requiredBackend, block))
    }

    /**
     * Called once from napi_init.cpp to populate the registry.
     * Defers to [OhosTestCases.registerAll] so the test list is centralized.
     */
    fun ensureInitialized() {
        if (!initialized) {
            initialized = true
            registerAllTestModules()
        }
    }

    val testCount: Int
        get() = tests.size

    fun testName(index: Int): String {
        if (index < 0 || index >= tests.size) return "<invalid:$index>"
        return tests[index].name
    }

    fun testSuite(index: Int): String {
        if (index < 0 || index >= tests.size) return ""
        return tests[index].suite
    }

    /**
     * Run a single test by index.
     * @return true if passed, false if failed (details in [lastError])
     */
    fun runComputationTest(index: Int): Boolean {
        if (index < 0 || index >= tests.size) {
            lastError = "Invalid test index: $index (count=$testCount)"
            return false
        }
        val test = tests[index]

        // Check backend compatibility
        val config = OhosTestConfiguration
        if (!config.shouldRunForBackend(test.requiredBackend)) {
            // Skip — treated as pass for the Hypium runner
            lastError = null
            return true
        }

        val result = runOhosInstrumentedTest(test.name, test.block)
        lastError = result.error
        return result.passed
    }

    fun error(): String? = lastError

    // ---- In-app test results (from InAppTestEntryPoint @Composable context) ----

    val inAppTestResultCount: Int
        get() = OhosInAppTestResults.results.size

    fun inAppTestResultName(index: Int): String {
        val results = OhosInAppTestResults.results
        return if (index < 0 || index >= results.size) "<invalid:$index>"
        else results[index].first
    }

    fun inAppTestResultPassed(index: Int): Boolean {
        val results = OhosInAppTestResults.results
        return index >= 0 && index < results.size && results[index].second
    }

    /**
     * Copy a Kotlin string into the static C string buffer and return a pointer.
     * Only valid until the next call to this function (single-threaded, sequential use).
     */
    internal fun copyToCString(s: String): CPointer<ByteVar>? {
        val bytes = s.encodeToByteArray()
        val len = minOf(bytes.size, stringBuffer.size - 1)
        bytes.copyInto(stringBuffer, 0, 0, len)
        stringBuffer[len] = 0
        return stringBufferPinned.addressOf(0)
    }
}

fun ohosComputationTest(
    name: String,
    suite: String,
    requiredBackend: String = "common",
    block: OhosTestContext.() -> Unit
) {
    OhosComputationTestRegistry.register(name, suite, requiredBackend, block)
}

// ---- @CName exports for NAPI ----

@CName("OHOS_ComputationTest_init")
fun OHOS_ComputationTest_init() {
    OhosComputationTestRegistry.ensureInitialized()
}

@CName("OHOS_ComputationTest_getCount")
fun OHOS_ComputationTest_getCount(): Int {
    OhosComputationTestRegistry.ensureInitialized()
    return OhosComputationTestRegistry.testCount
}

@CName("OHOS_ComputationTest_getName")
fun OHOS_ComputationTest_getName(index: Int): kotlinx.cinterop.CPointer<ByteVar>? {
    return OhosComputationTestRegistry.copyToCString(OhosComputationTestRegistry.testName(index))
}

@CName("OHOS_ComputationTest_getSuite")
fun OHOS_ComputationTest_getSuite(index: Int): kotlinx.cinterop.CPointer<ByteVar>? {
    return OhosComputationTestRegistry.copyToCString(OhosComputationTestRegistry.testSuite(index))
}

@CName("OHOS_ComputationTest_run")
fun OHOS_ComputationTest_run(index: Int): Int {
    return if (OhosComputationTestRegistry.runComputationTest(index)) 0 else 1
}

@CName("OHOS_ComputationTest_getError")
fun OHOS_ComputationTest_getError(): kotlinx.cinterop.CPointer<ByteVar>? {
    val err = OhosComputationTestRegistry.error() ?: ""
    return OhosComputationTestRegistry.copyToCString(err)
}

// ---- In-app test result NAPI exports ----

@CName("OHOS_InAppTestResult_getCount")
fun OHOS_InAppTestResult_getCount(): Int {
    return OhosComputationTestRegistry.inAppTestResultCount
}

@CName("OHOS_InAppTestResult_getName")
fun OHOS_InAppTestResult_getName(index: Int): kotlinx.cinterop.CPointer<ByteVar>? {
    return OhosComputationTestRegistry.copyToCString(OhosComputationTestRegistry.inAppTestResultName(index))
}

@CName("OHOS_InAppTestResult_getPassed")
fun OHOS_InAppTestResult_getPassed(index: Int): Int {
    return if (OhosComputationTestRegistry.inAppTestResultPassed(index)) 1 else 0
}

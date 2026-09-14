/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.test

import androidx.compose.runtime.snapshots.Snapshot
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import platform.posix.usleep

data class TestResult(
    val name: String,
    val passed: Boolean,
    val error: String? = null
)

interface OhosTestContext {
    fun waitForIdle(timeoutMillis: Long = 5_000)
    fun waitUntil(
        conditionDescription: String? = null,
        timeoutMillis: Long = 5_000,
        condition: () -> Boolean
    )
    fun delay(timeoutMillis: Long)
}

internal fun runOhosInstrumentedTest(
    testName: String,
    testBlock: OhosTestContext.() -> Unit
): TestResult = with(OhosInstrumentedTest()) {
    try {
        testBlock()
        TestResult(testName, passed = true)
    } catch (e: AssertionError) {
        TestResult(testName, passed = false, e.message)
    } catch (e: Exception) {
        TestResult(testName, passed = false, "${e::class.simpleName}: ${e.message}")
    } finally {
        tearDown()
    }
}

internal class OhosInstrumentedTest : OhosTestContext {

    private val isIdle: Boolean
        get() {
            val hadSnapshotChanges = Snapshot.current.hasPendingChanges()
            val isApplyObserverNotificationPending = Snapshot.isApplyObserverNotificationPending
            return !hadSnapshotChanges && !isApplyObserverNotificationPending
        }

    override fun waitForIdle(timeoutMillis: Long) {
        waitUntil(
            conditionDescription = "waitForIdle: timeout ${timeoutMillis}ms reached.",
            timeoutMillis = timeoutMillis
        ) { isIdle }
    }

    override fun waitUntil(
        conditionDescription: String?,
        timeoutMillis: Long,
        condition: () -> Boolean
    ) {
        val endTime = TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds
        while (!condition()) {
            if (TimeSource.Monotonic.markNow() > endTime) {
                throw AssertionError(
                    conditionDescription ?: "Timeout ${timeoutMillis}ms reached."
                )
            }
            usleep(5000u)
        }
    }

    override fun delay(timeoutMillis: Long) {
        usleep((timeoutMillis * 1000).toUInt())
    }

    fun tearDown() {
        // Cleanup placeholder
    }
}

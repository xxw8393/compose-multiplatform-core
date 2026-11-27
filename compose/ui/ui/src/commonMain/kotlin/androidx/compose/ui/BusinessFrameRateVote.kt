/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

@file:OptIn(ExperimentalTencentComposeUiApi::class)

package androidx.compose.ui

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Controls an explicit business frame-rate vote for the current Compose host.
 *
 * An active business vote takes precedence over automatic framework votes such as touch, scrolling,
 * and animation. When multiple business votes are active in one host, the highest requested frame
 * rate is submitted. Calls must be made from the UI thread.
 */
@ExperimentalTencentComposeUiApi
interface BusinessFrameRateVoteController {
    /**
     * Starts a vote in the inclusive range 24..120 frames per second.
     *
     * Release the returned handle when the business requirement ends.
     */
    fun requestFrameRate(expectedFramesPerSecond: Int): BusinessFrameRateVote
}

/** A lifecycle handle for one explicit business frame-rate vote. */
@ExperimentalTencentComposeUiApi
interface BusinessFrameRateVote {
    /** Updates this vote to a value in the inclusive range 24..120 frames per second. */
    fun updateFrameRate(expectedFramesPerSecond: Int)

    /** Releases this vote. Repeated calls are ignored. */
    fun release()
}

/**
 * The business frame-rate controller bound to the current Compose host.
 *
 * On platforms without an LTPO bridge, the default controller validates input and otherwise
 * performs no operation.
 */
@ExperimentalTencentComposeUiApi
val LocalBusinessFrameRateVoteController =
    staticCompositionLocalOf<BusinessFrameRateVoteController> {
        NoOpBusinessFrameRateVoteController
    }

private object NoOpBusinessFrameRateVoteController : BusinessFrameRateVoteController {
    override fun requestFrameRate(expectedFramesPerSecond: Int): BusinessFrameRateVote {
        validateBusinessFrameRate(expectedFramesPerSecond)
        return NoOpBusinessFrameRateVote
    }
}

private object NoOpBusinessFrameRateVote : BusinessFrameRateVote {
    override fun updateFrameRate(expectedFramesPerSecond: Int) {
        validateBusinessFrameRate(expectedFramesPerSecond)
    }

    override fun release() = Unit
}

internal fun validateBusinessFrameRate(expectedFramesPerSecond: Int) {
    require(expectedFramesPerSecond in 24..120) {
        "Business frame rate must be in the inclusive range 24..120: " + expectedFramesPerSecond
    }
}

/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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

package androidx.compose.ui.graphics

public object KLogConfig {
    public const val MIN_LOG_LEVEL: Int = 3
}

public enum class KLogLevel(public val value: Int) {
    DEBUG(2), INFO(3), WARN(4), ERROR(5), NONE(100)
}

public object kLog {
    @Suppress("NOTHING_TO_INLINE")
    public inline fun d(vararg values: Any?) {
        if (KLogConfig.MIN_LOG_LEVEL <= 2) {
            log(KLogLevel.DEBUG, null, *values)
        }
    }

    @Suppress("NOTHING_TO_INLINE")
    public inline fun i(vararg values: Any?) {
        if (KLogConfig.MIN_LOG_LEVEL <= 3) {
            log(KLogLevel.INFO, null, *values)
        }
    }

    @Suppress("NOTHING_TO_INLINE")
    public inline fun w(vararg values: Any?) {
        if (KLogConfig.MIN_LOG_LEVEL <= 4) {
            log(KLogLevel.WARN, null, *values)
        }
    }

    @Suppress("NOTHING_TO_INLINE")
    public inline fun e(vararg values: Any?) {
        if (KLogConfig.MIN_LOG_LEVEL <= 5) {
            log(KLogLevel.ERROR, null, *values)
        }
    }

    @PublishedApi
    internal fun log(level: KLogLevel, tag: String?, vararg values: Any?) {
        val tagStr = if (tag.isNullOrBlank()) "" else "[$tag]: "
        val levelTag = "[${level.name}] "
        println("${levelTag}${tagStr}${values.joinToString()}")
    }
}

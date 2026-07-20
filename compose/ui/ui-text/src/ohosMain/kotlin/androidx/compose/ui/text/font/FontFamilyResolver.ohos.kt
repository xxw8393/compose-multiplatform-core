/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.text.font

internal actual fun createPlatformResolveInterceptor(): PlatformResolveInterceptor =
    OhosPlatformResolveInterceptor

public object OHOSResolveInterceptor {
    public var fontWeightScale: Float = 1.0f
        set(value) {
            if (field != value) {
                field = value
                cache.clear()
            }
        }

    public var boldTextEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                cache.clear()
            }
        }

    private val cache = mutableMapOf<Int, FontWeight>()

    public fun interceptFontWeight(fontWeight: FontWeight): FontWeight {
        val finalFontWeight = if (boldTextEnabled) {
            FontWeight((fontWeight.weight + 200).coerceIn(1, 900))
        } else {
            fontWeight
        }

        if (fontWeightScale == 1.0f) {
            return finalFontWeight
        }

        val originalWeight = finalFontWeight.weight
        return cache[originalWeight] ?: FontWeight(
            (originalWeight * fontWeightScale).toInt().coerceIn(1, 900)
        ).also {
            cache[originalWeight] = it
        }
    }
}

private object OhosPlatformResolveInterceptor : PlatformResolveInterceptor {
    override fun interceptFontWeight(fontWeight: FontWeight): FontWeight =
        OHOSResolveInterceptor.interceptFontWeight(fontWeight)
}

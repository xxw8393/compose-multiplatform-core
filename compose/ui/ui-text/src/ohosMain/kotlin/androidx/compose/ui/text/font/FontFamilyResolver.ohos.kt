/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.text.font

import androidx.annotation.RestrictTo
import androidx.compose.ui.text.platform.installOhosPlatformFontLoadHookIfNeeded

internal actual fun createPlatformResolveInterceptor(): PlatformResolveInterceptor {
    installOhosPlatformFontLoadHookIfNeeded()
    return OHOSResolveInterceptor
}

/**
 * OHOS [Configuration.fontWeightScale]: multiplicative factor around **1.0 = standard**.
 * Typical device range **0.75 (finest) … 1.5 (thickest)** — values **below 1.0 thin** glyphs, above 1.0 bolden.
 * Same layering as [IOSResolveInterceptor] (single intercept point); not iOS +200 semantics.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public object OHOSResolveInterceptor : PlatformResolveInterceptor {

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public var fontWeightScale: Float = 1.0f
        set(value) {
            if (field != value) {
                field = value
                cache.clear()
            }
        }

    private val cache = mutableMapOf<Int, FontWeight>()

    override fun interceptFontFamily(fontFamily: FontFamily?): FontFamily? = fontFamily

    override fun interceptFontWeight(fontWeight: FontWeight): FontWeight {
        if (fontWeightScale == 1.0f) return fontWeight
        val originalWeight = fontWeight.weight
        cache[originalWeight]?.let { return it }
        val scaled = FontWeight((originalWeight * fontWeightScale).toInt().coerceIn(1, 900))
        cache[originalWeight] = scaled
        return scaled
    }
}

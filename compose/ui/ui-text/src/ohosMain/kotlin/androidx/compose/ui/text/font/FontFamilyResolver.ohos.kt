/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.text.font

import androidx.annotation.RestrictTo
import androidx.compose.ui.text.platform.installOhosPlatformFontLoadHookIfNeeded
import androidx.compose.ui.text.platform.makeSynchronizedObject
import androidx.compose.ui.text.platform.synchronized

internal actual fun createPlatformResolveInterceptor(): PlatformResolveInterceptor {
    installOhosPlatformFontLoadHookIfNeeded()
    return OHOSResolveInterceptor
}

/**
 * OHOS [Configuration.fontWeightScale]: multiplicative factor around **1.0 = standard**.
 * Typical device range **0.75 (finest) … 1.5 (thickest)** — values **below 1.0 thin** glyphs, above 1.0 bolden.
 * Same layering as [IOSResolveInterceptor] (single intercept point); not iOS +200 semantics.
 *
 * **Thread safety:** [fontWeightScale] updates (clear cache) and [interceptFontWeight] compute+put
 * share one lock. Background [androidx.compose.ui.text.font.preloadGlyphs] on
 * `Dispatchers.Default` must not publish a stale scaled weight after Main has already switched
 * scale and cleared the map (e.g. 1.2 → 480 written after a 1.5 clear that expects 600).
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public object OHOSResolveInterceptor : PlatformResolveInterceptor {

    private val lock = makeSynchronizedObject()
    private var scaleField: Float = 1.0f
    private val cache = mutableMapOf<Int, FontWeight>()

    @get:RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    @set:RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public var fontWeightScale: Float
        get() = synchronized(lock) { scaleField }
        set(value) {
            synchronized(lock) {
                if (scaleField != value) {
                    scaleField = value
                    cache.clear()
                }
            }
        }

    override fun interceptFontFamily(fontFamily: FontFamily?): FontFamily? = fontFamily

    override fun interceptFontWeight(fontWeight: FontWeight): FontWeight =
        synchronized(lock) {
            val scale = scaleField
            if (scale == 1.0f) return@synchronized fontWeight
            val originalWeight = fontWeight.weight
            cache[originalWeight]?.let { return@synchronized it }
            val scaled = FontWeight((originalWeight * scale).toInt().coerceIn(1, 900))
            // [scaleField] cannot change while we hold [lock]; put cannot outlive a concurrent clear.
            cache[originalWeight] = scaled
            scaled
        }
}

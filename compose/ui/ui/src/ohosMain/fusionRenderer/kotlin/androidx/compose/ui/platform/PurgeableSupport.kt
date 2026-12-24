/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.compose.ui.platform

import androidx.compose.ui.res.OhosPurgeableImageUsage
import org.jetbrains.skia.Image
import org.jetbrains.skia.impl.SkikoOverlayExports
import org.jetbrains.skia.pinPurgeableMemory
import org.jetbrains.skia.setPurgeableMemoryEnabled
import org.jetbrains.skia.unpinPurgeableMemory
import org.jetbrains.skiko.InternalSkikoApi

@OptIn(InternalSkikoApi::class)
private class FusionPixels(
    image: Image,
) : SkikoOverlayExports.PixelAccess {
    val usage =
        OhosPurgeableImageUsage(
            pin = { SkikoOverlayExports.pinPurgeableMemory(image) },
            unpin = { SkikoOverlayExports.unpinPurgeableMemory(image) },
            hasExclusiveNativeReference = { !image.isClosed && image.refCount == 1 },
        )

    override fun beforeExternalUse(): Boolean = usage.beforeExternalUse()
}

internal val Image.displayUsage: OhosPurgeableImageUsage?
    get() = (SkikoOverlayExports.pixelAccess(this) as? FusionPixels)?.usage

@OptIn(InternalSkikoApi::class)
internal fun installPurgeableSupport() {
    OhosImageMemoryPolicy.purgeablePolicy.configureOnce { enabled ->
        if (enabled) {
            SkikoOverlayExports.createPixelAccess = ::FusionPixels
            PlatformContextImpl.imageDrawObserverFactory = ::PurgeableImageDraws
        }
        SkikoOverlayExports.setPurgeableMemoryEnabled(enabled)
    }
}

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

package androidx.compose.ui.text.platform

import androidx.compose.ui.text.font.FontFamilyResolverImpl
import androidx.compose.ui.text.font.createFontFamilyResolver
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import org.jetbrains.skia.paragraph.TextStyle as SkTextStyle

@OptIn(ObsoleteWorkersApi::class)
class OhosTextStyleCacheTest {
    @Test
    fun cachesHaveSeparateOwnersAndAreReusedOnTheSameThread() {
        val callerCache = currentSkTextStyleCacheIdentity()
        val worker = Worker.start()
        try {
            val workerCache =
                worker.execute(TransferMode.SAFE, {}) { currentSkTextStyleCacheIdentity() }.result
            assertNotSame(callerCache, workerCache)
            assertSame(
                workerCache,
                worker.execute(TransferMode.SAFE, {}) { currentSkTextStyleCacheIdentity() }.result,
            )
            assertSame(callerCache, currentSkTextStyleCacheIdentity())
        } finally {
            worker.requestTermination().result
        }
    }

    @Test
    fun resolverCacheKeepsNativeStylesOnTheirCallingThreads() {
        val resolver = createFontFamilyResolver() as FontFamilyResolverImpl
        val otherResolver = createFontFamilyResolver() as FontFamilyResolverImpl
        val key = Any()
        val callerStyle = cachedStyle(resolver, key)
        val worker = Worker.start()
        try {
            val workerStyles =
                worker.execute(TransferMode.SAFE, { resolver to key }) { (resolver, key) ->
                    cachedStyle(resolver, key) to cachedStyle(resolver, key)
                }.result
            assertNotSame(callerStyle, workerStyles.first)
            assertSame(workerStyles.first, workerStyles.second)
            assertSame(callerStyle, cachedStyle(resolver, key))
            assertNotSame(callerStyle, cachedStyle(otherResolver, key))
        } finally {
            worker.requestTermination().result
        }
    }
}

private fun cachedStyle(resolver: FontFamilyResolverImpl, key: Any): SkTextStyle {
    val cacheForResolver = checkNotNull(PlatformFontLoadHook.paragraphStyleCacheForResolver)
    return cacheForResolver(resolver).getOrPut(key) { SkTextStyle() }
}

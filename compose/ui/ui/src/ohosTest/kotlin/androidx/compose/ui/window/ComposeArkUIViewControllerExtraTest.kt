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

package androidx.compose.ui.window

import androidx.compose.ui.arkui.extra.DefaultExtraStorage
import androidx.compose.ui.arkui.extra.ExtraStorage
import androidx.compose.ui.arkui.extra.Key
import androidx.compose.ui.napi.DisposableRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ComposeArkUIViewControllerExtraTest {
    private val key = Key<String>()

    @Test
    fun writesAndRemovesExtra() {
        val extras = DefaultExtraStorage()

        assertEquals(
            ArkUIViewControllerExtraWriteStatus.SUCCESS,
            writeComposeArkUIViewControllerExtra(extras, key, "toaster"),
        )
        assertEquals("toaster", extras[key])

        assertEquals(
            ArkUIViewControllerExtraWriteStatus.SUCCESS,
            writeComposeArkUIViewControllerExtra(extras, key, null),
        )
        assertNull(extras[key])
    }

    @Test
    fun reportsDisposedController() {
        assertEquals(
            ArkUIViewControllerExtraWriteStatus.DISPOSED,
            writeComposeArkUIViewControllerExtra(null, key, "toaster"),
        )
    }

    @Test
    fun reportsExtraWriteFailure() {
        val extras = object : ExtraStorage {
            override fun <T> set(key: Key<T>, value: T?) {
                error("write failed")
            }

            override fun <T> get(key: Key<T>): T? = null
        }

        assertEquals(
            ArkUIViewControllerExtraWriteStatus.WRITE_FAILURE,
            writeComposeArkUIViewControllerExtra(extras, key, "toaster"),
        )
    }

    @Test
    fun disposableReferenceIsClearedOnce() {
        val reference = DisposableRef("controller")

        reference.dispose()
        reference.dispose()
        assertNull(reference.get())
    }
}

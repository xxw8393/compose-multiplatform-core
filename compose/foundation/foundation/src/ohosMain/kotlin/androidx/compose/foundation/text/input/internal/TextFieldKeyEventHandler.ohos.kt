/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.foundation.text.input.internal

import androidx.compose.ui.input.key.KeyEvent

/** Factory function to create a platform specific [TextFieldKeyEventHandler]. */
//TODO: gongbin return no-op
internal actual fun createTextFieldKeyEventHandler(): TextFieldKeyEventHandler = createSkikoTextFieldKeyEventHandler()
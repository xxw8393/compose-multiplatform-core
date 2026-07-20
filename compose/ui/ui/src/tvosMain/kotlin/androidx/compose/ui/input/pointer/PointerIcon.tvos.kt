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

package androidx.compose.ui.input.pointer

private data class LinuxCursor(val id: String) : PointerIcon

internal actual val pointerIconDefault: PointerIcon = LinuxCursor("default")
internal actual val pointerIconCrosshair: PointerIcon = LinuxCursor("crosshair")
internal actual val pointerIconText: PointerIcon = LinuxCursor("text")
internal actual val pointerIconHand: PointerIcon = LinuxCursor("hand")

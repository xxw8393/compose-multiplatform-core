/*
 * Use of this source code is governed by the Apache 2.0 license.
 */

package androidx.compose.ui.platform.accessibility

import kotlin.concurrent.Volatile

/**
 * Inspect latch for structural queries while system accessibility is off.
 *
 * With system accessibility disabled, Compose does not build a semantics tree, so the event path stays quiet.
 * DevEco UI Viewer and hidumper still read CMP nodes in that state. The latch therefore opens when the
 * Mediator is created: `FindById` / `FindText` / `FindNext` can return element info without enabling the
 * full session (no focus or page events, no debounced scans, no event-path work).
 *
 * - `true` (default): open the latch when the Mediator is created. Do not wait for an ArkTS soft-off
 *   message or for the first `Find*`. Waiting misses the query when soft-off happens before the
 *   Mediator exists and the system sends no `Find*`.
 * - `false`: restore the lazy behavior. The latch opens only on ArkTS `setEnabled(false)` or on the
 *   first `Find*` callback.
 *
 * `false` reproduces "CMP nodes stay invisible in UI Viewer while accessibility is off". If they stay
 * invisible with `true`, the query never reached this Provider: while accessibility is off the system
 * does not forward `Find*` to the lower XComponent Provider, so the ExportTree binding direction has to change.
 */
@Volatile
var accessibilityInspectLatchUnattended: Boolean = true

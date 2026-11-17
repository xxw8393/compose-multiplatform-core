/*
 * Use of this source code is governed by the Apache 2.0 license.
 */

package androidx.compose.ui.platform.accessibility

import kotlin.concurrent.Volatile

/**
 * Unattended Inspect latch（System accessibility OFF structural query latch).
 *
 * When system accessibility is not enabled, Compose does not provide semantic trees by default (to avoid hot path overhead). DevEco UI Viewer /
 * hidumper CMP nodes are still read when a11y is closed, so by default ** pre-open ** Inspect latch when Mediator is created:
 * `FindById` / `FindText` / `FindNext` ElementInfo can be returned while ** not ** enabled Full session
 * （No focus/PAGE events, no debounce scans, no event hot path overhead).
 *
 * - `true`（Default, product behavior): Latch opens upon Mediator creation, does not rely on ArkTS soft-off messages, and does not rely on
 *   the first `Find*` Arrive (the latter will be missed when "soft-off is created earlier than Mediator + the system will not send Find*");
 * - `false`（Contrast/Regression Positioning): Revert Lazy Semantics--Only by ArkTS `setEnabled(false)` Soft Off or First
 *   `Find*` Callback is on.
 *
 * set `false` Reproduce "CMP node is not visible in UI Viewer when a11y is closed"; if set `true` After still can't see,
 * Indicates that the query has not reached the Provider at all (the system does not send the query to the lower XComponent Provider when a11y is not activated
 * `Find*`），Need to change the ExportTree binding direction.
 */
@Volatile
var accessibilityInspectLatchUnattended: Boolean = true

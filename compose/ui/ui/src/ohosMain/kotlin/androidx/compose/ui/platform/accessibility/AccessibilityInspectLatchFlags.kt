/*
 * Use of this source code is governed by the Apache 2.0 license.
 */

package androidx.compose.ui.platform.accessibility

import kotlin.concurrent.Volatile

/**
 * Unattended Inspect latch（系统无障碍 OFF 时的结构查询闩）。
 *
 * 系统无障碍未开启时，Compose 默认不对外提供语义树（避免热路径开销）。但 DevEco UI Viewer /
 * hidumper 在 a11y 关闭时仍要读 CMP 节点，因此默认在 Mediator 创建时**预开** Inspect 闩：
 * `FindById` / `FindText` / `FindNext` 可返回 ElementInfo，而**不**启用 Full session
 * （不发焦点/PAGE 事件、不跑 debounce 扫描、不产生事件热路径开销）。
 *
 * - `true`（默认，产品行为）：闩随 Mediator 创建即开，不依赖 ArkTS soft-off 消息，也不依赖
 *   首个 `Find*` 到达（后者在「soft-off 早于 Mediator 创建 + 系统不再下发 Find*」时会漏开）；
 * - `false`（对照 / 回归定位）：退回惰性语义 —— 仅由 ArkTS `setEnabled(false)` 软关或首个
 *   `Find*` 回调打开。
 *
 * 置 `false` 可复现「a11y 关闭时 UI Viewer 看不到 CMP 节点」；若置 `true` 后仍看不到，
 * 说明查询根本没到达 Provider（系统在 a11y 未激活时不向下层 XComponent Provider 下发
 * `Find*`），需改走 ExportTree 绑定方向。
 */
@Volatile
var accessibilityInspectLatchUnattended: Boolean = true

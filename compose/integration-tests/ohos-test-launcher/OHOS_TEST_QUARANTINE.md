# OHOS Visual Test Quarantine

隔离（quarantine）用于在不阻塞 CI 的前提下，临时跳过已知 flaky 或不稳定的 OHOS 真实渲染视觉用例。它由 Python gate 的 `--quarantine-file` 驱动，**不**修改 Kotlin catalog，**不**改变设备侧 `catalogTotal` 语义：被隔离的 case 不会被启动 ability（硬跳过），因此设备不会为其产生 `VISUAL_CASE_FAIL`。

## 格式

quarantine 文件是 markdown。每条隔离条目占一行，**必须**严格形如：

```text
- `case.id` reason: <原因>; owner: <责任人>; remove when: <移除条件>
```

- 行首必须是 `- \`反引号包围的 case id\``。
- 解析器（`read_quarantine_ids`）只识别 `- \`...\`` 前缀来提取 case id，其余 reason/owner/remove when 仅供人读。
- **畸形行会 fail-loud**：任何以 `- \`` 开头但解析不出 case id 的行，会让 `--self-test` / gate 直接报 `Malformed quarantine entry`。这是有意为之——quarantine 是安全机制，静默漏解析会让本该隔离的 flaky case 继续跑。
- 不以 `- \`` 开头的段落、标题、散文 bullet 会被忽略，可以保留解释性文字。

## CI tier 与 quarantine 的关系

| tier | quarantine 行为 |
| --- | --- |
| `smoke` | 读取并生效 |
| `expanded` | 读取并生效 |
| `full` | **忽略**（`full` 不得隐藏任何 case） |

`--tier full` 即使传了 `--quarantine-file` 也会忽略隔离，强制全量运行。

## 示例（切勿作为 active 条目提交）

```markdown
# OHOS Visual Test Quarantine

- `foundation.layout.row.weights` reason: golden 在 CI 设备上抖动; owner: ui; remove when: 重新录制 golden 并通过双 backend verify
```

## 准入要求

- 每条 active quarantine 必须有明确的 `remove when` 条件和 owner。
- 不允许把示例条目作为 active 隔离提交。
- 隔离只是临时手段；长期 flaky 的 case 应修复或降级为 non-golden 断言。

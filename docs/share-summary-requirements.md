# 分享总结现状说明

本文说明当前代码中的分享总结实现。文件名保留为 `share-summary-requirements.md`，用于兼容既有链接。

分享总结模块按任务配置读取 SQLite 中的分享记录标题，调用后台 AI Provider 生成报告，并在成功后把报告发布到 ParrotBox。分享页、封面和朗读由 ParrotBox 生成和托管，LinkPeek 记录分享页 ID、链接和生成状态。

## 目标与边界

当前实现支持：

- 创建、编辑、启停、逻辑删除分享总结任务。
- 每日、每周、每月任务。
- `CURRENT` / `PREVIOUS` 两种周期选择模式。
- 定时执行和手动执行。
- 按数据库中的 `PREVIEW_CREATED` 记录生成总结，不依赖 Meta 缓存。
- 按 `max_links` 限制 AI 输入，按 `min_links` 控制最小触发数量。
- 记录执行窗口、状态、链接数量、AI Provider、AI 耗时、报告和错误信息。
- 成功报告自动发布到 ParrotBox（可关闭），也可以手动发布。
- 重新生成分享页的封面或朗读（链接不变）。
- 整体重新生成：重写报告文字并发布为新的分享页。

当前实现不支持：

- 手动指定任意执行窗口。
- Cron 表达式。
- 不同任务之间的去重。
- 报告执行中的人工暂停或取消。
- 修改已发布分享页的标题或正文（ParrotBox 不支持），因此整体重新生成会换新链接。
- 版本历史：报告只保留当前正文和当前分享页。

## 核心概念

### 分享总结任务

分享总结任务是一条后台配置。任务字段对应 `share_summary_task`：

| 字段 | 说明 |
| --- | --- |
| `name` | 任务名称。 |
| `enabled` | 是否启用定时执行。 |
| `period_type` | `DAILY`、`WEEKLY`、`MONTHLY`。 |
| `period_selection_mode` | `CURRENT` 或 `PREVIOUS`。 |
| `run_time` | `HH:mm`。 |
| `day_of_week` | 周任务使用，`1..7` 表示周一到周日。 |
| `prompt` | 分享总结提示词。 |
| `max_links` | 输入 AI 的最大去重链接数，允许 `1..2000`，默认 `100`。 |
| `min_links` | 触发 AI 总结的最小去重链接数，允许 `1..2000`，默认 `1`。 |
| `deleted` / `deleted_at` | 逻辑删除标记和删除时间。 |

删除任务是逻辑删除。任务不再出现在启用扫描中，历史执行记录保留。

### 执行窗口

执行窗口采用左闭右开：

```text
window_start <= occurred_at < window_end
```

窗口由周期类型、周期选择模式、触发时间和系统时区共同决定。

`PREVIOUS` 表示上一完整周期：

| 周期 | 触发点 | 窗口 |
| --- | --- | --- |
| `DAILY` | 每天 `run_time` | 上一个自然日 |
| `WEEKLY` | 指定周几 `run_time` | 上一个自然周，周一到周日 |
| `MONTHLY` | 每月 1 日 `run_time` | 上一个自然月 |

`CURRENT` 表示当前周期截至触发点：

| 周期 | 触发点 | 窗口 |
| --- | --- | --- |
| `DAILY` | 每天 `run_time` | 当日 00:00 到触发时间 |
| `WEEKLY` | 指定周几 `run_time` | 本周周一 00:00 到触发时间 |
| `MONTHLY` | 月末 `run_time` | 当月 1 日 00:00 到月末触发时间 |

手动执行使用当前时间作为触发点，并按任务的 `period_selection_mode` 计算窗口。请求体中传入窗口覆盖会返回 400。

### 执行记录

执行记录对应 `share_summary_run`，保存任务快照、窗口、状态、输入规模、AI Provider、报告和错误信息。

状态：

| 状态 | 说明 |
| --- | --- |
| `RUNNING` | 已创建记录，正在查询数据或调用 AI。 |
| `SUCCESS` | AI 总结成功并保存报告。 |
| `EMPTY` | 没有可总结标题，或去重标题数量低于 `min_links`。 |
| `FAILED` | 查询、组装或 AI 调用失败。 |
| `SKIPPED` | 状态枚举保留，当前主要由代码逻辑跳过重复窗口，不主动落库。 |

长时间未完成的 `RUNNING` 记录会在后续调度扫描中被标记为失败。

## 数据来源

分享总结只读取数据库中的链接创建记录。

查询来源：

- `stats_event`
- `stats_link`

查询条件：

- `stats_event.event_type = 'PREVIEW_CREATED'`
- `stats_event.occurred_at` 落在执行窗口内
- `stats_event.preview_key = stats_link.preview_key`
- `stats_link.title` 非空

输入 AI 的链接字段主要包括：

| 字段 | 来源 | 用途 |
| --- | --- | --- |
| `first_occurred_at` | `stats_event.occurred_at` | 分享时间展示和同频排序。 |
| `preview_key` | `stats_event.preview_key` | 去重。 |
| `canonical_url` | `stats_link.canonical_url` | 报告输入中的链接。 |
| `provider_id` | `stats_event.provider_id` | 来源平台统计和排查。 |
| `title` | `stats_link.title` | AI 总结输入。 |
| `occurrence_count` | 聚合结果 | 高频链接优先。 |

标题集合规则：

- 标题为空的记录跳过。
- 按 `preview_key` 去重。
- 同一个 `preview_key` 在窗口内出现多次时，保留出现次数。
- 排序按出现次数倒序，再按首次出现时间升序。
- 去重数量超过 `max_links` 时截断输入。

## AI 总结请求

分享总结复用后台 AI Provider：

- 只使用启用的 Provider。
- 按排序依次 fallback。
- 每次尝试会记录 Provider 名称。
- 成功时记录 AI Provider 成功。
- 失败、空报告或异常会记录 AI Provider 失败，并可能触发自动降级。
- 分享总结请求超时 = Provider 超时 * `share_summary_timeout_multiplier`，并有上限保护。

Prompt 由三部分组成：

1. 系统级分享总结说明。
2. 任务配置中的 `prompt`。
3. 窗口和链接标题列表。

链接列表会包含标题、canonical URL 和分享时间。

## 定时执行

调度扫描逻辑：

1. 把超过 30 分钟仍为 `RUNNING` 的总结标记为失败。
2. 查询启用且未删除的分享总结任务。
3. 计算当前时间之前最近一个已经到期的窗口。
4. 只执行这一期：最近完成的定时窗口之后如果漏了多期（停机，或任务停用一段时间后重新启用），更早的窗口直接跳过，记 `share_summary_missed_windows_skipped` 日志，不补跑。每一期都会发布分享页并推送通知，补跑会把大量过期总结推送到聊天渠道。
5. 同一任务同一窗口已有 `SUCCESS`、`EMPTY` 或 `RUNNING` 定时记录时跳过。

幂等依据是：

```text
task_id + window_start + window_end + trigger_type=SCHEDULED
```

当前代码通过查询已有记录实现应用层幂等，不依赖数据库唯一约束。

## 手动执行

后台接口：

```text
POST /api/admin/share-summary/tasks/{taskId}/run
```

规则：

- 使用所选任务当前配置。
- `trigger_type = MANUAL`。
- 可重复执行同一窗口。
- 不推进定时任务的最近完成窗口。
- 请求体必须为空；传入手动窗口覆盖会返回 400。

## 发布到 ParrotBox

当分享总结执行记录最终保存为 `SUCCESS`，且 ParrotBox 已配置（地址和 API Key）并开启自动发布时，LinkPeek 在后台创建 ParrotBox 分享页，然后长轮询直到封面和朗读生成完成或超过 20 分钟。发布失败不会改变报告本身的状态。

- 配置：后台“分享总结 → 定时任务与配置 → ParrotBox 配置”，保存在 `provider_config`（`parrotbox`）。API Key 只写不读。“测试连接”用 `GET /api/v1/pages?limit=1` 检查地址和 Key，返回是否成功、耗时和简短错误。
- 分享页内容：标题为默认分享标题（例如 `LinkPeek - 2026年第22周周报`），副标题为统计窗口和链接数，正文为报告 Markdown，来源名为 `LinkPeek`，可选封面风格。
- 状态：`NOT_PUBLISHED`、`PUBLISHING`、`READY`、`PARTIAL`、`FAILED`，规则、重试、启动恢复和日志事件见 [架构说明](./architecture.md#parrotbox-发布流程)。
- 通知：每次发布操作落定时触发一次 `SHARE_SUMMARY_PAGE_READY`（封面已就绪）或 `SHARE_SUMMARY_PAGE_FAILED`，见 [Webhook 通知](./webhook-notification-requirements.md)。

后台报告列表的阶段显示“文字”和“分享页”（含封面、朗读状态）；操作为“查看”“分享”（复制分享链接、打开分享页）和“更多”（发布到 ParrotBox、重新生成封面、重新生成朗读、整体重新生成、删除报告），按当前状态启用。报告详情显示渲染后的报告和原始 Markdown、分享页链接、封面预览、朗读播放器、状态、错误和时间，以及“文字”“分享页”“整体”的阶段耗时。发布进行中时列表和详情每 3 秒自动刷新。

同一条报告同时只允许一个发布类操作；进行中时其他操作返回 409。

### 重新生成封面或朗读

调用 ParrotBox `POST /api/v1/pages/{id}/regenerate`，分享链接不变，新文件生成前 ParrotBox 继续展示旧文件；随后重新轮询并按同样规则落定状态和通知。页面已在 ParrotBox 撤销时请求会被拒绝，后台显示 ParrotBox 返回的原因。

### 整体重新生成

沿用原记录的统计窗口，在该窗口重新查询数据，按任务当前提示词和 AI Provider 重写报告。重写成功后替换报告正文，并在 ParrotBox 创建一个新的分享页、把报告指向它。ParrotBox 不能修改已发布页面的内容，所以分享链接会变化；原分享页保留在 ParrotBox，不会被删除，需要时在 ParrotBox 后台撤销或删除。重写失败（AI 失败或窗口内没有足够链接）时，报告正文和分享页都保持不变，后台显示失败原因。任务已删除时不能整体重新生成。

接口异步返回 `202`，支持 `Idempotency-Key`：同一个 Key 重复提交只返回当前状态，不会再次生成；后台按钮提交期间不可重复点击。状态保存在 `regeneration_status`：`RUNNING`、`SUCCESS`、`FAILED`。服务重启时仍为 `RUNNING` 的会记为失败。定时窗口的判断不受整体重新生成影响。

## 后台 API

所有接口复用后台登录鉴权。

任务：

```text
GET    /api/admin/share-summary/tasks
POST   /api/admin/share-summary/tasks
PUT    /api/admin/share-summary/tasks/{taskId}
DELETE /api/admin/share-summary/tasks/{taskId}
POST   /api/admin/share-summary/tasks/{taskId}/run
```

执行记录：

```text
GET    /api/admin/share-summary/runs
GET    /api/admin/share-summary/runs/{runId}
DELETE /api/admin/share-summary/runs/{runId}
POST   /api/admin/share-summary/runs/{runId}/publish
POST   /api/admin/share-summary/runs/{runId}/cover/regenerate
POST   /api/admin/share-summary/runs/{runId}/narration/regenerate
POST   /api/admin/share-summary/runs/{runId}/regenerate      (Idempotency-Key)
```

ParrotBox 配置：

```text
GET    /api/admin/share-summary/parrotbox-config
PUT    /api/admin/share-summary/parrotbox-config
POST   /api/admin/share-summary/parrotbox-config/test
```

这些接口出错时返回 JSON `{"status": ..., "message": "..."}`：参数或状态不满足返回 400，操作冲突返回 409，ParrotBox 拒绝同步请求或无法连接返回 502。

## 异常和边界

- 窗口内没有链接创建记录：保存 `EMPTY`。
- 窗口内记录都没有标题：保存 `EMPTY`。
- 去重标题数低于 `min_links`：保存 `EMPTY`。
- AI Provider 未配置或全部禁用：保存 `FAILED`。
- AI Provider 全部失败或返回空报告：保存 `FAILED`。
- 标题数量超过 `max_links`：截断输入，但记录原始数量、去重数量和实际输入数量。
- Prompt 变更后，历史记录使用 `prompt_snapshot` 保持可追溯。
- 任务停用后不再定时执行，历史记录保留。
- 删除任务后不再定时执行，历史记录保留。
- 删除执行记录时会尽力删除它当前的 ParrotBox 分享页；删除失败只记日志，本地记录照常删除。整体重新生成替换下来的旧分享页不会被删除。
- 服务停机或任务停用期间错过执行时间：恢复后只生成最近一期，更早的窗口不再生成。

## 从旧版本升级

迁移到 ParrotBox 之前，LinkPeek 自己生成分享图和音频、提供 `/share-summary/...` 公开报告页，并为整体重新生成保存版本。升级后：

- 这些功能、接口和相关表都已删除；历史分享图、音频和公开页面不再提供（`{CACHE_DIR}/share-summary/` 下的旧文件可以手动删除）。
- 每份报告只保留一条记录：发布过整体重新生成版本的报告保留最后展示的正文，其余版本记录删除。
- 所有历史报告的分享页状态为“未发布”，需要时可手动“发布到 ParrotBox”。
- 旧的分享图、音频通知任务迁移到分享页事件，详见 [Webhook 通知](./webhook-notification-requirements.md#从旧事件迁移)。

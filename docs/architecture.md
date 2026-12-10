# 架构说明

本文描述当前代码中的运行结构和主要数据流。具体 schema 见 [数据库表结构](./database-schema.md)，provider 扩展契约见 [Provider 开发指南](./provider-development.md)。

## 运行形态

LinkPeek 以单个 Spring Boot 应用运行，内部由多个 Maven 模块组合完成。

```text
client -> /preview?url=... -> server controller -> provider registry -> provider
                                      |                 |
                                      |                 -> canonical URL + metadata
                                      |
                                      -> disk cache -> meta/thumb/video files
                                      |
                                      -> AI title service -> ordered AI providers
                                      |
                                      -> sqlite stats -> dashboard/api/admin
                                      |
                                      -> bounded warmup executor -> metadata cache + stats link title

admin -> share summary task -> AI summary -> share_summary_run
                                      |
                                      +-> publish executor -> ParrotBox /api/v1/pages (create, long-poll)
                                                               -> page/cover/narration on run -> notification event

internal events -> notification service -> webhook delivery records -> external systems

LAN MCP client -> POST /mcp (guards) -> LinkContentService -> provider registry -> provider resolve + enrichForAiTitle
                                              |
                                              -> disk cache (base preview key + derived content key)
```

## 模块边界

- `linkpeek-core`：定义核心模型、错误类型、URL 规范化工具、爬虫匹配和 `PreviewProvider` SPI。
- `linkpeek-provider-bilibili`：Bilibili URL 识别、短链解析、元数据抓取、缩略图下载；AI 标题可由后台开关控制。
- `linkpeek-provider-gaphub`：GapHub 主题链接解析、HTML 元数据抓取和标题卡片生成。
- `linkpeek-provider-linuxdo`：LINUX DO 主题链接解析、HTML 元数据抓取、Cookie 配置读取和标题卡片生成。
- `linkpeek-provider-nga`：NGA 帖子 URL 识别、登录态配置读取、页面抓取、GBK 解码和标题卡片生成。
- `linkpeek-provider-v2ex`：V2EX 话题页解析、回复锚点归一化、AI 标题上下文补齐和标题卡片生成。
- `linkpeek-provider-template`：新增 provider 的最小骨架示例。
- `linkpeek-server`：HTTP 路由、运行配置、缓存、日志、SQLite、Dashboard、管理后台、AI 标题、分享总结、ParrotBox 发布、通知投递和只读 MCP 接口。
- `bubblepilot-plugin`（仓库根目录）：BubblePilot 插件包，`plugin.json` 的版本与 `/mcp` 的 `serverInfo.version` 保持一致（`McpControllerTest` 校验）。

## 预览请求流程

支持判定接口 `/api/preview/support?url=...` 只执行快速 URL 形态判断。它不会 canonicalize、抓取上游、写缓存或记录统计。

`/preview` 请求流程：

1. 校验输入 URL。
2. provider registry 通过 `supports(URI)` 选择匹配的内容 provider。
3. provider 将原始链接规范化为 canonical URL。
4. 服务端根据 canonical URL 计算基础 `PreviewKey`。
5. 解析 `style`：空值走基础预览；普通值转大写匹配后台 Style Prompt；`FREESTYLE` 从已有 Style Prompt 中随机选择。
6. 命中 Style Prompt 时，用 `canonical URL + style + prompt hash` 生成 styled `PreviewKey`。
7. 爬虫请求进入元数据解析、缓存和 HTML 渲染分支。
8. 普通浏览器请求记录打开事件并 302 跳转原始链接，不同步生成 AI 标题。
9. 普通浏览器请求如果发现元数据未缓存，会投递有界异步预热任务。
10. 缩略图和视频请求走 `/media/thumb/{previewKey}.jpg`、`/media/video/{previewKey}.mp4`，由缓存和 provider 下载能力处理。

爬虫判定按 `linkpeek.crawler-signatures` 对 User-Agent 做不区分大小写的包含匹配，默认包括 `facebookexternalhit`、`Facebot`、`Twitterbot`、`Applebot` 和 BubblePilot 的 `BubblePilot-LinkPreview`。

## MCP 读取流程

`/mcp` 由 `McpController`（协议）、`McpTools`（工具定义）和 `LinkContentService`（读取）实现，只有一个只读工具 `read_link_content`。无状态 Streamable HTTP：每个 POST 是一条 JSON-RPC 消息或一批，支持 `initialize`、`notifications/initialized`、`ping`、`tools/list`、`tools/call`，协议版本 `2025-11-25`、`2025-06-18`、`2025-03-26`、`2024-11-05`（未知版本回落到 `2025-06-18`）。GET、DELETE 返回 405（`Allow: POST`）。

请求检查顺序：

1. 未配置 `linkpeek.mcp.token`（`LINKPEEK_MCP_TOKEN`）：404。
2. 带 `X-Forwarded-For`、`X-Real-IP` 或 `Forwarded`：404。公网域名经 Cloudflare、Nginx Proxy Manager、frp 转发，一定带这些头；BubblePilot 在局域网直连，不带。这一步在校验 Token 之前，公网无法试探 Token。
3. 带 `Origin`：403。
4. `Authorization: Bearer <token>` 不匹配：401。比较两边的 SHA-256 摘要，用 `MessageDigest.isEqual`。

读取流程：

1. LinkPeek 分享链接（主机名等于 `linkpeek.base-url` 的主机名，路径为 base-url 路径加 `/preview`，带 `url` 参数）解包为里面的原始链接，其余参数忽略；其他链接原样使用。非 http(s) 或格式错误为 `INVALID_URL`。
2. 与 `/preview` 相同的 `PreviewService.prepare` 选择 provider 并规范化；没有 provider 为 `UNSUPPORTED_URL`。
3. 读取缓存键 `contentKey = sha256(previewKey + "\nlinkpeek-content=enriched-v1")`，命中直接返回（`cacheHit: true`），不限流。
4. 未命中时先从滑动一分钟窗口限流器取一个配额（`linkpeek.mcp.cold-fetch-per-minute`，默认 8，`0` 不限），不足为 `RATE_LIMITED`，不抓取。
5. 在有界线程池 `linkContentExecutor`（2 线程，队列 16，队列满按 `RATE_LIMITED`）中：持 `contentKey` 的锁再查一次缓存；调用 `PreviewService.loadBasePreview` 取基础元数据（与预览共用缓存和锁，不触发 AI 标题和统计）；总是调用 provider 的 `enrichForAiTitle`；结果写入 `contentKey`，不改动基础预览的缓存条目。
6. 请求线程最多等待 `linkpeek.mcp.read-timeout`（默认 25 秒，低于 BubblePilot 默认的 30 秒工具超时），超时返回 `UPSTREAM_FETCH_FAILED`，抓取任务不取消，完成后照常写缓存。provider 抛错同样为 `UPSTREAM_FETCH_FAILED`，返回内容只有固定文案。
7. `rawContent` 按 Unicode 码点截断到 `maxChars`。

总是补齐的原因：V2EX 和 LINUX DO 的基础 `rawContent` 已有主楼，回帖只在 `enrichForAiTitle` 中抓取；Bilibili 只在 `rawContent` 为空时用标题和简介补齐；NGA、GapHub 在基础解析时已包含页面上的回帖，不覆盖该方法。

各 provider 的上游请求都使用 `DOWNLOAD_TIMEOUT`（默认 120 秒）作为连接超时和单次请求超时，LINUX DO 的 curl 兜底也用同一个值；一次冷读取最多包含基础抓取和补齐抓取两次请求，所以需要上面的整体等待上限。Bilibili `b23.tv` 短链在规范化时就要请求一次，这一步不受限流和整体等待上限约束。

MCP 读取不写 `stats_event`、`stats_link`，不调用 `AiTitleService`，不发布抓取失败通知，也不影响分享总结。日志事件（不含正文和 Token）：`mcp_tool_called`、`mcp_tool_failed`、`mcp_request_rejected`、`link_content_fetch_failed`、`link_content_timeout`、`link_content_prepare_failed`。

## AI 标题流程

- AI 标题只在爬虫预览创建分支中尝试。
- 文本卡片 provider 通过 `generated://...` 缩略图和非空 `rawContent` 默认支持 AI 标题。
- provider 可以覆盖 `enrichForAiTitle(...)` 补齐正文，也可以覆盖 `supportsAiTitle(...)` 改变支持规则。
- AI 请求使用后台启用的 AI Provider，按 `sort_order ASC, id ASC` fallback。
- AI 请求成功会记录成功并写入 styled 元数据缓存。
- AI 请求失败、空返回或 provider 不支持 AI 标题时，回退基础元数据和原标题。
- AI Provider 失败会进入失败计数；自动降级开启且达到阈值时，Provider 会被移动到排序列表最后。
- AI Provider 请求失败和自动降级都可以触发通知事件。

## 分享总结流程

分享总结任务由后台维护，调度扫描会定期处理启用且未删除的任务。

1. 根据 `period_type`、`period_selection_mode`、`run_time` 和可选 `day_of_week` 计算应执行窗口。
2. 同一任务同一窗口如果已有 `SUCCESS`、`EMPTY` 或 `RUNNING` 定时记录，则跳过。
3. 查询 `stats_event` + `stats_link` 中窗口内的 `PREVIEW_CREATED` 标题。
4. 按链接去重和频次排序，受 `max_links` 限制。
5. 无标题或去重数量低于 `min_links` 时保存 `EMPTY`。
6. 调用 AI Provider 生成报告，成功后保存 `SUCCESS`。
7. 成功报告发布 `ShareSummaryTextSucceededEvent`；ParrotBox 已配置且开启自动发布时进入发布流程。

调度扫描还会把超过 30 分钟仍为 RUNNING 的总结标记为失败，避免重启后长时间悬挂。

## ParrotBox 发布流程

分享页、封面和朗读由 ParrotBox 生成和托管，LinkPeek 只保存页面 ID、链接和状态（`share_summary_run` 的 `parrotbox_page_*`、`page_status`、`cover_*`、`narration_*`、`publish_*` 列）。实现在 `ShareSummaryPublishService`、`ParrotBoxClient` 和 `ParrotBoxConfigService`。

- 配置保存在 `provider_config`（`provider_id = 'parrotbox'`）：`base_url`、`api_key`、`auto_publish`、`image_style`。API Key 只写不读，后台只返回 `apiKeyConfigured`；通用的平台配置接口不返回、也不能修改这些值。
- 地址由管理员配置，允许局域网地址（不套用 Webhook 的内网限制）。专用 `parrotBoxHttpClient` 连接超时 10 秒、不跟随重定向；普通请求超时 30 秒，长轮询请求超时为等待时间加 30 秒。
- 发布任务在有界线程池 `shareSummaryPublishExecutor`（2 线程，队列 64）中执行；队列满时本次发布直接记为失败。
- 同一条报告同时只允许一个发布类操作（发布、重新生成封面/朗读、整体重新生成、删除），其余请求返回 409。

一次发布：

1. 记录 `page_status = PUBLISHING` 和 `publish_requested_at`。
2. `POST /api/v1/pages`：`title` 为默认分享标题（`ShareSummaryReportTitles`），`subtitle` 为统计窗口和链接数，`markdown` 为报告正文，`source_name = LinkPeek`，可选 `image_style`，`wait_seconds = 0`。保存页面 ID、链接和资产状态。
3. 反复 `GET /api/v1/pages/{id}?wait_seconds=150`，每次更新资产状态，直到 `ready` 或页面不再 active，最长等待 20 分钟（从请求时间算起）。网络错误、5xx、408、429 每 5 秒重试；其他 4xx（例如 404 页面已删除、401 Key 无效）直接失败。
4. 按下面的规则落定状态，写入 `publish_settled_at` 和错误信息，并只触发一次通知。

状态规则（`ShareSummaryPageStatus`）：

| 状态 | 条件 |
| --- | --- |
| `NOT_PUBLISHED` | 没有发布过：未配置、关闭自动发布，或迁移前的历史报告 |
| `PUBLISHING` | 正在创建页面，或封面/朗读仍在生成 |
| `READY` | 封面已就绪，朗读已就绪或未生成（ParrotBox 未配置 TTS） |
| `PARTIAL` | 页面可用但不完整：封面就绪而朗读失败/超时；或封面失败但仍有旧封面或朗读可用 |
| `FAILED` | 创建失败、页面在 ParrotBox 上被撤销/过期/删除，或封面和朗读都不可用 |

截止时仍在生成的资产按超时处理。状态为 `READY` 或封面就绪的 `PARTIAL` 时触发 `SHARE_SUMMARY_PAGE_READY`，其余触发 `SHARE_SUMMARY_PAGE_FAILED`。落定使用条件更新（`page_status = 'PUBLISHING' AND publish_requested_at = ?`），重复轮询或恢复不会重复通知。

手动操作：

- 发布到 ParrotBox：仅限文字成功且未发布或发布失败的报告；会创建新页面。
- 重新生成封面/朗读：同步调用 `POST /api/v1/pages/{id}/regenerate`，成功后回到 PUBLISHING 并重新轮询；链接不变，新文件就绪前 ParrotBox 继续展示旧文件。ParrotBox 拒绝（例如页面已撤销）时返回 502 和原因，报告状态不变。
- 整体重新生成：带 `Idempotency-Key`，同一个 Key 重复提交只返回当前状态。`regeneration_status = RUNNING` 期间按原统计窗口和当前任务提示词重写正文；成功后（`SUCCESS`）创建新页面并把报告指向它，旧页面保留在 ParrotBox。重写失败（`FAILED`）时正文和分享页都不变。
- 删除报告：先尽力 `DELETE /api/v1/pages/{id}`，失败只记日志，本地记录照常删除。被整体重新生成替换掉的旧页面不会删除。

启动恢复：应用就绪后，继续轮询仍为 PUBLISHING 且有页面 ID 的报告（截止时间仍按原请求时间计算）；没有页面 ID 的（创建请求是否到达 ParrotBox 未知）记为失败，需要重新发布；仍为 RUNNING 的整体重新生成记为失败。

日志事件（不含 Key 和报告正文）：`share_summary_page_publish_queued`、`share_summary_page_created`、`share_summary_page_create_failed`、`share_summary_page_poll_failed`、`share_summary_page_settled`、`share_summary_page_regenerate_requested`、`share_summary_page_regenerate_failed`、`share_summary_page_replacing`、`share_summary_page_deleted`、`share_summary_page_delete_failed`、`share_summary_regeneration_requested`、`share_summary_regeneration_failed`、`share_summary_publish_rejected`、`share_summary_publish_resumed`、`parrotbox_config_saved`、`parrotbox_connection_test_failed`。

## 通知流程

通知系统由事件 Schema、渠道、任务和发送记录组成。

1. 内部事件产生后，通知服务查询启用且事件类型匹配的通知任务。
2. 对 `SHARE_SUMMARY_PAGE_READY` 和 `SHARE_SUMMARY_PAGE_FAILED` 任务，还会按分享总结任务 ID、周期类型、触发方式做过滤。
3. 服务端根据事件 Schema 校验并渲染任务模板。
4. 渠道 Body 模板只支持 `message.body` 和 `message.bodyJson`。
5. 每个启用渠道创建一条 `notification_delivery` 记录。
6. Webhook 在线程池中发送，失败时按规则最多尝试 3 次。
7. 发送完成后记录状态、HTTP 状态码、响应摘要、错误信息、耗时和尝试次数。

Webhook 发送时固定添加：

- `Content-Type: application/json`
- `User-Agent: LinkPeek-Webhook/1.0`
- `X-LinkPeek-Event`
- `X-LinkPeek-Timestamp`
- 可选 `X-LinkPeek-Signature`

URL 校验会阻止内网和本机地址。自定义 Header 不允许覆盖 `Host`、`Content-Length`、`Connection`、`Transfer-Encoding`。

## 缓存与存储

默认根目录由 `CACHE_DIR` 指定。

```text
{CACHE_DIR}/meta/{previewKey}.json
{CACHE_DIR}/meta/{contentKey}.json      # MCP 读取的补齐元数据，contentKey 由 previewKey 派生
{CACHE_DIR}/thumb/{previewKey}.jpg
{CACHE_DIR}/video/{previewKey}.mp4
```

元数据和缩略图使用 TTL 控制新鲜度；缓存淘汰采用基于最后修改时间的近似 LRU。分享总结的封面和朗读文件存放在 ParrotBox。旧版本留下的 `{CACHE_DIR}/share-summary/` 目录不再使用，也不会被自动清理，可以手动删除。

## 运行配置

- 部署级配置来自环境变量，例如 `BASE_URL`、`CACHE_DIR`、`DOWNLOAD_TIMEOUT`、日志路径和预热线程数。
- 后台运行配置写入 SQLite，包括 Prompt、论坛 Cookie、AI Provider、AI Provider 自动降级、分享总结任务、ParrotBox 配置和通知配置。
- SQLite 默认使用 WAL、`synchronous=NORMAL`、5 秒 busy timeout，并关闭 foreign key enforcement。
- 当前没有版本化 migration 工具，启动时执行 `stats-schema.sql`，再由 `StatisticsConfiguration` 做幂等列迁移和少量兼容性重建。

## 统计设计

- 事件库默认路径是 `/data/stats/linkpeek.db`。
- 统计写入直接发生在 Web 控制器、媒体代理、预热和错误分支，不依赖离线日志回放。
- 统计事件包含 URL、style、AI Provider、AI 耗时、抓取耗时、缓存命中、客户端类型和错误码。
- `STATS_EVENT_DEDUPE_TTL` 和 `STATS_EVENT_DEDUPE_MAX_ENTRIES` 控制内存去重，减少短时间重复事件。
- Dashboard 通过 `/api/stats/dashboard` 聚合 SQLite，再由 `/dashboard` 页面展示。
- 根路径 `/` 固定跳转到 `/dashboard`；轻量探活是 `/api/health`。

<p align="center">
  <img src="assets/brand/linkpeek-icon.png" width="128" alt="LinkPeek 图标" />
</p>

<h1 align="center">LinkPeek</h1>

<p align="center">
  <strong>让分享到聊天里的链接，都有一张好看的预览卡片。</strong>
</p>

<p align="center">
  <a href="https://linkpeek.jianyutan.com/dashboard">在线体验</a> ·
  <a href="#快速开始">快速开始</a> ·
  <a href="docs/chrome-extension.md">Chrome 扩展</a> ·
  <a href="docs/linkpeek.sh">Raycast 脚本</a> ·
  <a href="https://www.icloud.com/shortcuts/5cce870e64ff48e0853bd77485191fa7">iOS 快捷指令</a>
</p>

<p align="center">
  <a href="https://github.com/shigella520/LinkPeek/actions/workflows/ci.yml"><img src="https://github.com/shigella520/LinkPeek/actions/workflows/ci.yml/badge.svg" alt="CI" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-yellow.svg" alt="MIT License" /></a>
  <a href="https://openjdk.org/projects/jdk/17/"><img src="https://img.shields.io/badge/Java-17-ED8B00?logo=openjdk&logoColor=white" alt="Java 17" /></a>
  <a href="https://spring.io/projects/spring-boot"><img src="https://img.shields.io/badge/Spring_Boot-3.3-6DB33F?logo=springboot&logoColor=white" alt="Spring Boot 3.3" /></a>
</p>

很多网站的链接发到 iMessage 等聊天软件里，只显示一个光秃秃的网址，或者预览卡片里是登录页、错误页。LinkPeek 是一个链接预览代理：把原始链接换成 LinkPeek 的分享链接，聊天软件抓取时会得到一张标题清楚、带封面图的预览卡片；朋友点开时，照常跳转到原始页面。

- **卡片稳定好看**：为 Bilibili、V2EX、NGA、LINUX DO、GapHub 生成标准的 Open Graph 预览，标题、描述、封面一应俱全。
- **AI 标题**：纯文字帖子可以按你设定的风格，由 AI 改写成一行更吸引人的标题。
- **分享总结**：按天、周、月把大家分享过的链接汇总成一份 AI 报告，发布到 [ParrotBox](https://github.com/shigella520/ParrotBox) 生成带封面和朗读的分享页，再推送到群里。
- **给 AI 读帖子**：提供只读的 MCP 工具，[BubblePilot](https://github.com/shigella520/BubblePilot) 这类 AI 应用可以直接读取支持平台的帖子正文和回帖。
- **数据看板**：看谁分享了什么、打开了多少次、哪些链接最热门。
- **随手可用**：Dashboard、Chrome 扩展、Raycast 脚本和 iOS 快捷指令都能一键生成分享链接。

> 在线体验的管理密码是 `linkpeek`。在 Dashboard 连续按 3 下 `6` 会显示后台入口。

## 使用预览

![LinkPeek Dashboard](docs/preview-dashboard.png)

![LinkPeek 在 iMessage 中的预览卡片](docs/preview-usage.png)

![LinkPeek 分享总结封面](docs/report-image.png)

## 支持的平台

| 平台 | 预览卡片 |
| --- | --- |
| Bilibili | 视频封面、标题和简介；可在后台开启 AI 标题 |
| V2EX | 话题标题卡片，支持 AI 标题 |
| NGA | 帖子标题卡片，支持 AI 标题；可在后台配置登录态 |
| LINUX DO | 主题标题卡片，支持 AI 标题；可在后台配置 Cookie |
| GapHub | 主题标题卡片，支持 AI 标题 |

其他平台可以按[新增平台](#新增平台)的方式扩展。

## 如何工作

1. 把原始链接交给 LinkPeek，得到 `https://你的域名/preview?url=<原始链接>` 形式的分享链接。
2. 聊天软件的抓取器访问这个链接时，LinkPeek 解析原始页面，返回带标题、描述和封面的 Open Graph 页面，聊天里就显示出预览卡片。结果会缓存，同一个链接不会反复抓取。
3. 真人点开链接时，LinkPeek 记录一次打开，然后跳转到原始页面。
4. 如果带了 `style` 参数，纯文字帖子会按对应风格由 AI 生成标题；AI 失败时自动退回原始标题，卡片照常可用。

## 快速开始

### 启动

使用 GHCR 上的镜像：

```bash
docker run -d --name linkpeek \
  -p 8080:8080 \
  -e BASE_URL=https://preview.example.com \
  -e TZ=Asia/Shanghai \
  -e STATS_ADMIN_PASSWORD=换成你的管理密码 \
  -v linkpeek-data:/data \
  ghcr.io/shigella520/linkpeek:latest
```

也可以用仓库里的 `docker-compose.yml` 从源码构建：

```bash
docker compose up -d --build
```

`BASE_URL` 必须是聊天软件能访问到的公网地址，建议使用 HTTPS。`/data` 保存缓存、数据库、分享资产和日志，需要持久化。

### 生成分享链接

最简单的方式是打开 `/dashboard`，粘贴原始链接，复制生成的分享链接。Dashboard 会先判断链接是否支持；不支持的链接可以直接复制原链接。

也可以自己拼：把原始链接 URL 编码后放到 `url` 参数里：

```text
https://preview.example.com/preview?url=https%3A%2F%2Fwww.v2ex.com%2Ft%2F1206093
```

想让 AI 改写标题，追加 `style` 参数。`style` 对应后台配置的风格；`FREESTYLE` 表示随机挑一种：

```text
https://preview.example.com/preview?url=https%3A%2F%2Fwww.v2ex.com%2Ft%2F1206093&style=FREESTYLE
```

### 其他入口

- **Chrome 扩展**：在网页上按快捷键（macOS 默认 `Command+Shift+L`）生成当前页面的分享链接，还可以把登录 Cookie 同步给 LinkPeek。安装和配置见 [Chrome 扩展配置文档](docs/chrome-extension.md)。
- **Raycast 脚本**：[linkpeek.sh](docs/linkpeek.sh)。复制原始链接后运行，分享链接会直接放回剪贴板。自部署时改脚本开头的 `base_url`。
- **iOS 快捷指令**：[安装快捷指令](https://www.icloud.com/shortcuts/5cce870e64ff48e0853bd77485191fa7)。在 App 的分享菜单里点“LinkPeek 分享”，生成链接后直接打开 iMessage。

<p align="center"><img src="docs/快捷指令使用指南.png" width="420" alt="iOS 快捷指令使用指南" /></p>

### 常用地址

| 地址 | 用途 |
| --- | --- |
| `/dashboard` | 数据看板和分享链接生成器 |
| `/admin/login` | 管理后台 |
| `/preview?url=...&style=...` | 分享链接 |
| `/api/preview/support?url=...` | 判断链接是否支持预览 |
| `/api/preview/styles` | 查询可用的风格 |
| `/api/health` | 健康检查 |
| `/mcp` | 只读 MCP 接口，仅限局域网调用，需要设置 `LINKPEEK_MCP_TOKEN` |
| `/doc.html` | 接口文档 |

## 功能说明

### AI 标题

在后台的“提示词设置”里，为每种风格写一段提示词（例如“标题党”“新闻腔”“文艺”），再在“AI 服务配置”里添加一个或多个 AI 服务。

- 分享链接带上 `style=风格名` 就会使用对应风格；`FREESTYLE` 会随机选一种。
- 多个 AI 服务按顺序依次尝试，前一个失败自动换下一个；可开启自动降级，把连续失败的服务挪到最后。
- 不同风格的标题分开缓存，互不影响。
- Bilibili 这类本身有封面的卡片默认使用原始标题和封面，可在后台单独开启 AI 标题。

### 分享总结

在后台“分享总结”里创建每日、每周或每月任务。到点后，LinkPeek 汇总这段时间大家分享过的链接，由 AI 写成一份报告。

分享页、封面图和朗读音频由同一台 NAS 上的 ParrotBox 生成和托管：报告文字生成成功后，LinkPeek 调用 ParrotBox 的 HTTP API 创建分享页，再等待封面和朗读生成完成，记录分享链接和各项状态。发到聊天里是带封面的卡片，页面上可以直接收听朗读。

- 在“分享总结 → 定时任务与配置 → ParrotBox 配置”里填写 ParrotBox 地址（局域网地址即可，例如 `http://192.168.31.75:8080`）和在 ParrotBox 后台创建的 API Key，可用“测试连接”检查。API Key 保存后不会再返回给浏览器，留空保存表示不修改。
- 默认开启“报告生成成功后自动发布”；关闭后可在报告的“更多”菜单里手动“发布到 ParrotBox”。还可以填写封面风格，作为 ParrotBox 的 `image_style`。
- 报告列表的“更多”菜单可以重新生成封面或朗读，分享链接不变，新文件生成前继续展示旧版本。
- “整体重新生成”会按原统计窗口重写报告文字，并发布成一个新的分享页。ParrotBox 不能修改已发布页面的内容，所以分享链接会变化；原分享页保留在 ParrotBox，需要时到 ParrotBox 后台撤销或删除。
- 删除报告时会顺带删除它当前的 ParrotBox 分享页；删除失败只记日志，不影响删除报告。
- 发布结果通过 Webhook 推送出去，例如发到 BlueBubbles，让机器人自动发到群里。

迁移到 ParrotBox 之前由 LinkPeek 自己生成的分享图、音频和 `/share-summary/...` 公开页面已不再提供；升级时这些历史记录会被删除，报告正文保留，需要分享时可重新发布。

### Webhook 通知

在后台“通知管理”里配置通知渠道和通知任务，事件发生时向外部系统发送请求。可选事件：

| 事件 | 触发时机 |
| --- | --- |
| `SHARE_SUMMARY_PAGE_READY` | 分享页已生成：发布到 ParrotBox 后封面已就绪（朗读成功、未生成或失败） |
| `SHARE_SUMMARY_PAGE_FAILED` | 分享页生成失败：创建分享页失败、封面未生成、页面已撤销或等待超时 |
| `AI_PROVIDER_REQUEST_FAILED` | AI 服务请求失败 |
| `AI_PROVIDER_AUTO_DOWNGRADED` | AI 服务被自动降级 |
| `DATA_CRAWL_REQUEST_FAILED` | 抓取原始页面失败 |

请求支持自定义 Header 和 Body 模板（只能使用该事件提供的占位符）、HMAC-SHA256 签名，失败自动重试，最多 3 次，发送记录可在后台查看和重发。分享页事件可以按分享总结任务、周期和触发方式过滤，模板里可以用 `{{page.url}}`、`{{page.title}}`、`{{page.coverUrl}}` 等占位符。

升级后，原来订阅分享图、音频事件的通知任务会自动改为对应的分享页事件，模板里能对应上的占位符（例如 `{{image.ogShareUrl}}` → `{{page.url}}`）会自动替换；对应不上的（例如 `{{image.model}}`）保留原样，这样的任务需要在后台编辑模板后才能继续发送。

为了安全，默认不允许向内网地址发送。如果要发给局域网里的 BlueBubbles 等服务，设置环境变量放行对应主机：

```yaml
WEBHOOK_ALLOWED_PRIVATE_HOSTS: "192.168.31.11"
```

多个主机用逗号分隔，填 IP 或域名，不含协议、端口和路径，不支持通配符或网段。修改后需要重建容器。

### 读取帖子正文（MCP）

设置 `LINKPEEK_MCP_TOKEN` 后，LinkPeek 在 `POST /mcp` 提供一个只读的 MCP 工具 `read_link_content`（Streamable HTTP，无状态，直接返回 JSON），让 AI 应用读取帖子的标题、简介、正文和回帖。

- 参数 `url` 可以是 LinkPeek 分享链接（`/preview?url=...`，主机名与 `BASE_URL` 相同时取出里面的原始链接，忽略 `style` 等参数），也可以是 V2EX、NGA、LINUX DO、Bilibili、GapHub 的原始链接；`maxChars`（500–12000，默认 6000）限制返回的正文长度，超出时 `truncated` 为 true。
- 正文 `rawContent` 分为“原标题”“正文”“回帖”几段，每个平台最多约 12000 字。V2EX、LINUX DO 的回帖是额外抓取的，所以读取结果和分享卡片分开缓存，缓存时间同 `CACHE_TTL_SECONDS`；后台“预览事件”里清理某条链接的缓存时一并清理。
- 读取不会写入统计、不会生成 AI 标题，也不会出现在分享总结里。
- 需要访问原网站的读取（缓存未命中）每分钟最多 `LINKPEEK_MCP_COLD_FETCH_PER_MINUTE` 次（默认 8），超出返回 `RATE_LIMITED`；缓存命中的读取不受限制。单次读取最多等待 `LINKPEEK_MCP_READ_TIMEOUT`（默认 25 秒），超时返回 `UPSTREAM_FETCH_FAILED`，后台的抓取会继续完成并写入缓存。
- 错误以工具错误返回（`isError: true`），包含 `code`、`message` 和给模型的 `guidance`：`INVALID_URL`、`UNSUPPORTED_URL`（建议改用通用网页抓取工具）、`RATE_LIMITED`、`UPSTREAM_FETCH_FAILED`（不要盲目重试），参数不符合定义时为 `INVALID_ARGUMENT`。返回内容不含堆栈、Cookie 或内部地址。
- 鉴权使用 `Authorization: Bearer <LINKPEEK_MCP_TOKEN>`，不对返回 401；不设置这个变量时 `/mcp` 不存在（404）。
- `/mcp` 只给局域网用：公网请求经过反向代理时一定带有 `X-Forwarded-For`、`X-Real-IP` 或 `Forwarded`，带这些请求头的请求一律按不存在处理（404），在检查 Token 之前就拒绝；带 `Origin` 的浏览器请求返回 403。反向代理请保留这些请求头。

BubblePilot 抓取链接预览时使用的 `BubblePilot-LinkPreview` 也算作聊天软件抓取器，会拿到预览卡片而不是 302 跳转。

### 接入 BubblePilot

`bubblepilot-plugin/` 是现成的 BubblePilot 插件包，包含 MCP 连接配置和一份技能说明（什么时候用 LinkPeek 读帖子、失败时怎么办、如何区分楼主和回帖）。BubblePilot 不需要改代码。

1. 生成一个足够长的随机字符串（例如 `openssl rand -hex 32`），设置为 LinkPeek 的 `LINKPEEK_MCP_TOKEN`，重建容器。
2. 在 BubblePilot 插件管理里从 Git 导入本仓库的 `bubblepilot-plugin` 目录。
3. 连接地址默认是 `http://192.168.31.72:51593/mcp`，按实际的局域网地址修改；认证选 Bearer、填入同一个 Token，并打开“允许内网地址”。不要填公网域名，经过反向代理的请求会被拒绝。
4. 批准工具，在工作流的 AI 节点里勾选这个插件并发布。

其他支持 Streamable HTTP 的 MCP 客户端也可以在局域网内用同样的地址和 Token 接入。

### 管理后台

访问 `/admin/login`，用 `STATS_ADMIN_PASSWORD` 登录（不设置这个变量时后台关闭）。后台包括：

- **提示词设置**：标题格式要求和各个风格的提示词。
- **AI 服务配置**：AI 服务、模型、超时、排序、连通性测试和自动降级。
- **平台配置**：Bilibili 的 AI 标题开关、LINUX DO 的 Cookie、NGA 的登录态。
- **分享总结**：报告列表、定时任务和 ParrotBox 配置。
- **通知管理**：通知渠道、通知任务、发送记录。
- **服务日志和预览事件**：查看日志、清理缓存、查看和清理统计数据。

连续输错密码会被暂时锁定，时间逐次加倍，最长 15 分钟。

## 配置项

部署相关的配置通过环境变量设置；提示词、AI 服务、平台 Cookie、分享总结（包括 ParrotBox 地址和 API Key）和通知都在管理后台配置。

| 变量名 | 默认值 | 说明 |
| --- | --- | --- |
| `BASE_URL` | `http://localhost:8080` | 服务对外地址，预览分享链接和封面地址都用它 |
| `PORT` | `8080` | 监听端口 |
| `TZ` | 系统时区 | 时区，影响统计和分享总结的日期 |
| `STATS_ADMIN_PASSWORD` | 空 | 管理后台密码，设置后启用后台 |
| `ADMIN_COOKIE_SECURE` | `auto` | 后台登录 Cookie 的 Secure 属性；`auto` 在 `BASE_URL` 为 https 时开启 |
| `CACHE_DIR` | `/data/cache` | 预览信息和封面的缓存目录 |
| `STATS_DB_PATH` | `/data/stats/linkpeek.db` | SQLite 数据库路径 |
| `CACHE_TTL_SECONDS` | `86400` | 预览信息和封面的缓存时间（秒） |
| `CACHE_MAX_SIZE_GB` | `10` | 缓存空间上限 |
| `STATS_RETENTION_DAYS` | `180` | 统计数据保留天数 |
| `DOWNLOAD_TIMEOUT` | `120s` | 抓取原始页面和下载图片的超时 |
| `PREVIEW_WARMUP_ENABLED` | `true` | 真人打开链接后，是否在后台提前抓取预览信息 |
| `PREVIEW_WARMUP_THREADS` | `2` | 提前抓取的线程数 |
| `PREVIEW_WARMUP_QUEUE_CAPACITY` | `64` | 提前抓取的队列上限 |
| `WEBHOOK_ALLOWED_PRIVATE_HOSTS` | 空 | 允许 Webhook 访问的内网主机，逗号分隔 |
| `LINKPEEK_MCP_TOKEN` | 空 | `/mcp` 的 Bearer Token，设置后启用只读 MCP 接口 |
| `LINKPEEK_MCP_COLD_FETCH_PER_MINUTE` | `8` | MCP 读取每分钟最多访问原网站的次数，`0` 表示不限制 |
| `LINKPEEK_MCP_READ_TIMEOUT` | `25s` | MCP 单次读取最长等待时间 |
| `WEB_ICON_PATH` | 空 | 自定义网页图标文件路径 |
| `LOG_LEVEL` | `INFO` | 日志级别 |
| `LOG_FILE_PATH` | `/data/logs/linkpeek.log` | 日志文件路径，后台日志页也读取它 |
| `LOG_FILE_MAX_SIZE` | `10MB` | 单个日志文件上限 |
| `LOG_FILE_MAX_HISTORY` | `14` | 日志文件保留数量 |
| `LOG_FILE_TOTAL_SIZE_CAP` | `200MB` | 日志总大小上限 |
| `STATS_EVENT_DEDUPE_TTL` | `2m` | 统计事件去重时间窗口 |
| `STATS_EVENT_DEDUPE_MAX_ENTRIES` | `10000` | 统计事件去重的最大条目数 |
| `VIDEO_MAX_QUALITY` | `480` | 预留的视频能力最高清晰度 |

## 部署建议

- 通过公网 HTTPS 提供服务，聊天软件抓取预览的成功率更高。
- 前面放一层 Nginx 等反向代理，负责 TLS、访问日志和基础限流。
- 整个 `/data` 目录持久化，避免重建容器后缓存、数据库和日志丢失。从旧版本升级后，`/data/cache/share-summary/` 下的历史分享图和音频不再使用，可以手动删除。
- 管理后台、数据库、日志和 `/data` 目录按生产权限保护：里面有 Cookie、AI Key、ParrotBox API Key 和 Webhook 密钥。
- `/mcp` 只在局域网内直连使用；反向代理需要带上 `X-Forwarded-For` 或 `X-Real-IP`，这样经公网过来的请求会被拒绝。

## 新增平台

每个平台是一个独立模块，实现 `PreviewProvider` 接口：

1. 实现 `supports()`（只做快速的网址判断，Dashboard 和 Raycast 脚本都靠它判断是否支持）、`canonicalize()` 和 `resolve()`。
2. 想支持 AI 标题，提供 `rawContent` 或覆盖 `enrichForAiTitle()` / `supportsAiTitle()`。
3. 需要封面等媒体时，覆盖 `downloadThumbnail()` 或 `downloadVideo()`。
4. 在 `linkpeek-server` 中注册为 Spring Bean，并为网址匹配、规范化、解析和媒体下载补上测试。

可以从 [TemplatePreviewProvider](./linkpeek-provider-template/src/main/java/io/github/shigella520/linkpeek/provider/template/TemplatePreviewProvider.java) 开始，详细说明见 [Provider 开发指南](./docs/provider-development.md)。

## 本地开发

```bash
./mvnw -B verify    # 构建并运行测试

./scripts/start-dev.sh   # 启动本地服务，管理密码 test，数据放在 .cache/linkpeek-dev
```

项目结构：

| 模块 | 内容 |
| --- | --- |
| `linkpeek-core` | 核心模型、网址规范化和平台扩展接口 |
| `linkpeek-provider-*` | 各平台的网址识别、解析和封面下载 |
| `linkpeek-provider-template` | 新增平台的模板 |
| `linkpeek-server` | Spring Boot 服务：预览、缓存、统计、Dashboard、管理后台、AI 标题、分享总结、通知和 MCP 接口 |
| `extensions/linkpeek-chrome` | Chrome 扩展 |
| `bubblepilot-plugin` | BubblePilot 插件包 |

更多文档：

- [架构说明](./docs/architecture.md)
- [数据库表结构](./docs/database-schema.md)
- [Provider 开发指南](./docs/provider-development.md)
- [DEV 镜像发布指南](./docs/publish-dev-image-workflow.md)

## 常见问题：`PKIX path building failed`

如果日志里出现：

```text
javax.net.ssl.SSLHandshakeException: PKIX path building failed
```

一般不是 LinkPeek 的问题，而是 Java 不信任当前的 HTTPS 证书链。常见原因是开着公司或校园网代理，或者 Clash、Surge、Charles 之类的 HTTPS 代理和抓包工具（`curl` 用系统证书，Java 用自己的证书库，所以 `curl` 正常而 Java 报错）。

按顺序尝试：

1. 关掉系统代理、抓包工具或 HTTPS 中间人代理后重试。
2. 必须经过代理时，把代理的根证书导出为 `ca.crt`，导入 JDK 证书库（默认密码通常是 `changeit`）：

   ```bash
   keytool -importcert \
     -alias local-proxy-ca \
     -file /path/to/ca.crt \
     -keystore "$JAVA_HOME/lib/security/cacerts"
   ```

3. 不想改全局 JDK 时，启动时单独指定证书库：

   ```bash
   ./mvnw -pl linkpeek-server -am spring-boot:run \
     -Dspring-boot.run.jvmArguments='-Djavax.net.ssl.trustStore=/path/to/truststore.jks -Djavax.net.ssl.trustStorePassword=changeit'
   ```

4. 验证是否恢复：

   ```bash
   curl -A "facebookexternalhit/1.1" \
     "http://localhost:8080/preview?url=https%3A%2F%2Fwww.bilibili.com%2Fvideo%2FBV1McSQBEE71"
   ```

   不再返回 `Preview Error` 就说明解决了。

## 许可证

LinkPeek 使用 [MIT License](LICENSE) 开源，可自由使用、修改、分发和商用，但需保留原始版权声明和许可证文本。

## 友情链接

<p align="center">
  <a href="https://linux.do" target="_blank">
    <img src="https://img.shields.io/badge/LINUX-DO-FFB003?style=for-the-badge&logo=linux&logoColor=white" alt="LINUX DO" />
  </a>
</p>

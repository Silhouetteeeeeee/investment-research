# API 与接口

三组对外契约：HTTP/SSE（前端 ↔ `app`）、工具契约（模型 ↔ `core.tool`）、端口契约（`core` ↔ `data`）。全部以代码为准。

## 1. HTTP 接口

鉴权：除公开路径外，所有请求必须带 `Authorization: Bearer <APP_API_TOKEN>`，否则 401 `{"error":"unauthorized"}`（UTF-8）。公开路径见 `app/.../security/SecurityConfig.java:20-33`。

审计：除 `/api/metrics`（监控页 3 秒轮询，避免刷屏）外，每个 `/api/**` 请求由 `AuditLogFilter` 写一行 JSON 到 `var/logs/audit.log`（方法、路径、状态、耗时、来源 IP、鉴权结果、是否异步），不记录请求体、查询串和 `Authorization` 头。

| 方法 | 路径 | 控制器 | 说明 |
| --- | --- | --- | --- |
| GET | `/health` | `HealthController` | `text/plain` 返回 `ok`，免鉴权 |
| GET | `/`、`/index.html`、`/app.js`、`/safe-url.js`、`/styles.css`、`/boot.js`、`/assets/**` | 静态资源 | 由 `spring.web.resources.static-locations=file:./frontend/` 托管 |
| POST | `/api/ask` | `AskController` | 提问，SSE 流；`Content-Type: text/event-stream` |
| GET | `/api/conversations?query=` | `ConversationController` | 最近会话，固定上限 `RECENT_LIMIT=50` |
| GET | `/api/conversations/{id}` | `ConversationController` | 会话详情 + 消息 + 上下文占用 |
| GET | `/api/conversations/{id}/evidence?source_id=` | `ConversationController` | 按来源 id 回取工具原始数据；缺 `source_id` → 400 `{"error":"missing source_id"}` |
| GET | `/api/conversations/{id}/runs/{runId}` | `ConversationController` | 运行原文；`runId` 必须匹配 `[0-9A-Za-z_-]{8,64}`，响应 `Cache-Control: no-store` |
| POST | `/api/conversations/{id}/delete` | `ConversationController` | 删除会话：消息 → 运行文件 → Agent 会话 |
| GET | `/api/research/companies?query=` | `ResearchController` | 研究档案公司列表 |
| GET | `/api/research/companies/{code}?section=&limit=&offset=&status=` | `ResearchController` | 档案详情/分页；`code` 必须 `\d{6}` 否则 404；未知 `section` → 400 `{"error":"unknown section"}`；`limit` 夹到 1..500，默认 200 |
| POST | `/api/research/companies/{code}/facts/{factId}/confirm` | `ResearchController` | 用户确认待核验事实。正文 `{"basis":""}`：空 basis 表示人工确认；非空必须是结构化 source id（独立核验）。网页/新闻/公告来源 → 400 `{"error":"..."}`；代码或记录不存在 → 404 |
| GET | `/api/metrics` | `MetricsController` | 系统 CPU/内存 + 各工具调用次数、成功率、平均/P95/P99；进程内存、启动以来，缓存命中不计入 |
| GET | `/api/data-sources` | `DataSourceController` | 数据源登记：`notice` 与 `sources[]`（id、名称、数据、端点、缓存、延迟、许可、引用前缀）。与 `DataSourceCatalog` 同一份 |
| GET | `/api/stocks/{code}/kline?days=120` | `StockChartController` | 个股日线（前复权）；`code` 必须 `\d{6}` 否则 404；`days` 夹到 20..500，非法值按 120；优先腾讯、东财兜底，结果落 `kline_daily`；两家都失败且有旧缓存时返回旧缓存 |
| GET | `/api/trading/state?date=` | `TradingController` | 当日（或指定日）交易状态：账户、持仓、计划、成交、复盘、阶段、tick、规则；只读，不触发上游报价 |
| GET | `/api/trading/dates` | `TradingController` | 有阶段记录的交易日列表（最近 30 个） |
| GET | `/api/trading/equity` | `TradingController` | 权益快照序列 |
| GET | `/api/trading/phases/{id}` | `TradingController` | 单个阶段元数据 + `payload_json`（answer/thinking/trace/raw/run）；不存在 → 404 `{"error":"..."}` |
| GET | `/api/trading/journals?limit=100` | `TradingController` | 复盘归档：全部日期的复盘，倒序，`limit` 夹到 1..500；每条带 `date`、`phase`、`text`、`phase_id`、`sources` |
| GET | `/api/trading/experience` | `TradingController` | Agent 维护的长期经验文档：`{"content": "...", "updated_at": "..."}`；文件不存在时 content 为空串、updated_at 为 null |
| GET | `/api/trading/stream` | `TradingController` | 交易 SSE：`phase`、`monitor`、`tool`、`thinking`、`text`、`heartbeat` |

会话不存在时统一 404 `{"error":"not found"}`。

### `GET /api/stocks/{code}/kline`

供会话右侧日 K 面板直接读，不经过模型。响应 `{"code":"600519","days":120,"bars":[{date,open,close,high,low,volume,amount}],"attribution":{...}}`，`date` 为 `YYYY-MM-DD`，价格为前复权，`volume` 单位是股。`attribution` 含 `provider`（腾讯证券）、`fallback`（东方财富）、`delay`、`as_of`（K 线里最晚的日期）。

数据源顺序：腾讯 `fqkline`（一次最多 800 根，这里固定取 500 根）→ 东财 `push2his`（`fqt=1`）。取回后按 `code + trade_date` upsert 进 `kline_daily`；同一只股票当天只请求一次，15:00 前抓过的收盘后再刷新一次。腾讯不返回成交额，此时 `amount` 为 `null`。

### `GET /api/metrics`

返回 `system` 与 `tools` 两段：`system` 含 `cpu`、`processCpu`（均 0..1，-1 表示 JDK 暂不可用）、`cores`、`heapUsed`、`heapMax`、`nonHeapUsed`、`memoryUsed`、`memoryTotal`、`uptimeMs`、`threads`（字节/毫秒/个数）；`tools[]` 含 `name`、`count`、`successes`、`successRate`、`lastMs`、`avgMs`、`p95Ms`、`p99Ms`。统计只覆盖真实执行（缓存命中不经过 `ToolRegistry.run`），百分位取每个工具最近 500 次样本，进程重启清零。

### `POST /api/ask`

请求体：

```json
{ "conversation_id": 1, "question": "东鹏饮料靠什么赚钱" }
```

- `conversation_id` 可省略/null/0，表示新会话。
- `question` 为空白 → 400 `{"error":"empty question"}`（普通 JSON，不是 SSE）。
- 响应头：`Cache-Control: no-cache`、`X-Accel-Buffering: no`（禁止 Nginx 缓冲）。
- 超时：`SseEmitter` 10 分钟（`AskController.TIMEOUT_MS`）。超时会中断工作线程（`FutureTask.cancel(true)`，Reactor `blockLast` 随即取消上游订阅），再结束 emitter；已拿到的部分不落库，会话里会留一条 `error` 消息。超时不是断线，不会撤回用户消息。
- 限额：进引擎前就会拒绝过长问题、调用方并发/每分钟/每天、全局并发，以及已经用完的当日模型额度。拒绝是一条 SSE `error`（不是 HTTP 错误），`text` 为给用户看的句子，不建会话。调用方键是当前认证 principal 的名字。
- 预算：模型 token 与联网搜索按上海自然日计全局账。额度在一轮模型调用中被打穿时，下一轮不再打模型；搜索额度用尽时工具不打上游，并停掉这次研究。这两种都落成 `error` 消息，文案不带「研究失败：」前缀。
- 线程：实际工作跑在 `askExecutor`（虚拟线程池，`ApiConfig`）。
- 未配置 `DEEPSEEK_API_KEY` 时，引擎是 `UnavailableEngine`，直接推一条 `{"type":"error","code":"assistant_unavailable","text":"助手不可用"}`，不建会话。缺密钥的原因只写日志。

### `GET /api/trading/experience`

`var/trading/experience.md` 的只读视图：`content` 为 Markdown 原文，`updated_at` 是文件修改时间
（`uuuu-MM-dd'T'HH:mm:ss.SSSSSS`，Asia/Shanghai）。写入只发生在收盘阶段，由工具
`save_trading_experience` 整篇覆盖；覆盖前保留 `experience.md.bak`。

### `GET /api/trading/state`

金额一律是**分**（`long`），前端负责除 100 显示。顶层字段：

```text
date, account{cash,initial,equity,day_pnl},
positions[{code,name,shares,available,avg_cost,price,value,pnl}],
plan{id,phase,version,status,notes,items[...]},
orders[], journals[], phases[{id,phase,status,started_at,finished_at,run_id,error}],
tick{checked_at,quotes[],executed[]}, today_status,
rules{initial_capital,lot,max_positions,max_single_position_pct,commission_rate_pct,min_commission,stamp_tax_rate_pct,t_plus_one}
```

价格优先级：当天用 `QuoteCache`（盘中最近一次报价）→ 当天 tick 的报价 JSON → 权益快照价格 → 成本价。
`today_status` 用 `TradingDayGate.cachedStatus`，不探测上游：`TRADING` / `HOLIDAY` / `UNCONFIRMED`。

### `GET /api/trading/journals`

复盘按日归档、永久保存在 `trade_journal`；这个接口把档案倒序取出，供「交易」页的「复盘归档」逐篇阅读。
每条 `{id,date,phase,text,run_id,phase_id,sources}`：`sources` 取自同日期同阶段 `trading_phase.payload_json`，
因此正文里的 `[[source_id]]` 引用在档案里也能点开；阶段缺失或 payload 损坏时 `sources` 为空、正文照常返回。

### `GET /api/trading/stream`

`text/event-stream`，超时 30 分钟；订阅后立刻发一帧 `heartbeat` 把响应头刷出去，此后每 20 秒一次心跳。
无订阅者时事件直接丢弃，不影响落库。事件：

| type | 字段 | 何时发 |
| --- | --- | --- |
| `phase` | `status`（started/finished）、`phase`、`date`、`record` | 阶段开始/结束 |
| `monitor` | `checked_at`、`quotes`、`executed`、`error` | 每次盘中轮询 |
| `tool` | `name`、`company`、`ok`、`cached`、`duration_ms` | 交易 Agent 调工具 |
| `thinking` / `text` | `delta` | 阶段内的流式输出。阶段模型返回后，若正文还没以模拟盘声明结尾，会再补一条 `text` |
| `heartbeat` | — | 订阅时与每 20 秒 |

## 2. SSE 协议

服务端在 `AskService.ask` 中按顺序发事件，`SseWriter` 序列化为 `data: <json>\n\n`。前端 `frontend/app.js` 按 `\n\n` 切帧、解析 `data:`。

| type | 字段 | 何时发 |
| --- | --- | --- |
| `warning` | `text` | 没识别出公司，且问题也不是概念/通用问答；只此一条，连接随后结束 |
| `state` | `conversation_id`、`code`、`name`、`notice` | 路由完成后；`notice` 仅在切换公司/大盘时非空：「已切换到 X（code），开始新对话。」 |
| `meter` | `usage` | 初始一次；流式文本每 ≥400ms 一次；`discard`/`tool` 后各一次 |
| `text` | `delta` | 模型流式输出片段。成功结束前，若已流出的正文还没以固定声明结尾，会再推一条声明增量（模型没流出正文时，这条增量是「最终正文 + 声明」） |
| `discard` | — | 模型开始调工具时，丢弃本轮已流出的草稿文本 |
| `tool` | `name`、`company`、`ok`、`cached`、`duration_ms` | 每次工具执行结束 |
| `done` | `conversation_id`、`title`、`message`、`usage` | 成功收尾 |
| `error` | `code`、`text`、`conversation_id`、`run` | 引擎抛异常。`code` 为 `research_failed`，`text` 固定「研究失败」；异常原文只进日志和运行记录 |

`usage` 结构（`ContextMeter.usage`）：

```json
{ "tokens": 1234, "budget_tokens": 55000, "hard_tokens": 80000,
  "percent": 2.2, "ratio": 0.0224, "level": "normal" }
```

`level`：`normal`（<80%）、`warn`（≥80%）、`over`（≥100%，按 55k 预算算）。

`done.message` 结构：

```json
{ "role": "assistant", "text": "...", "sources": [...], "trace": [...],
  "issues": [...], "run": {"id": "20261031T111246-0da539f0", "file_bytes": 4321} }
```

- `sources[i]`：`id`、`label`、`detail`、`as_of`、`fetched_at`、`url`、`provider`、`delay`。后两项由 `DataSourceCatalog` 按引用 id 补上，匹配不到时为空串。模型看到的工具 JSON（`toModelJson`）也会带上非空的 `provider` / `delay`；与 Python 金标准比对的 `toMessageJson()` 不加这两个字段。
- `trace[i]`：`round`、`name`、`arguments`、`ok`、`company`、`as_of`、`error`、`sources`、`cached`、`duration_ms`。
- `issues` 只放前 2 条且跳过空串（Python `[:2]` 后过滤）。
- `text` 一定以固定声明结尾，不依赖模型是否自己写过免责声明。声明全文是 `PublicNotice.RESEARCH`：「以上内容仅为公开信息的整理与情景说明，不构成证券投资咨询，也不构成任何买卖、仓位或目标价建议。市场有风险，决策请独立判断。」模型用了别的句子时，这句仍会再追加一次；已经以这句结尾则不重复。落库的助手消息与 `done.message.text` 相同。
- 这是产品侧的展示约束，不是法律结论。对外发布前仍需持牌法律审核。
- 交易阶段回答（`/api/trading/phases/{id}` 的 `answer`，以及阶段流结束前补上的 `text` 增量）以 `PublicNotice.SIMULATED_TRADING` 结尾：「模拟盘的历史结果不代表未来收益。模拟成交未计入滑点，费用也不完整。以上内容不构成证券投资咨询或任何实盘操作建议。」
- 落库版本额外带 `raw`（工具消息原文），SSE 不下发。`raw` 仍是模型原文，不含服务端追加的声明。

客户端断连：`SseWriter` 记下 `clientGone`，`AskController` 在容器 `onError`/`onCompletion` 上中断工作线程，`AgentEngine` 取消模型订阅并把会话目录还原成提问前。还没写上回复的用户消息会被撤回；这次新建、里面已经没有消息的会话连同 Agent 会话一起删掉。已经落库的回复保留（`AskServiceTest.client_disconnect_mid_run_drops_the_unpaired_user_message`）。

## 3. 工具契约

### 3.1 `ToolResult`

`core/.../domain/ToolResult.java`：

```java
record ToolResult(boolean ok, String company, String asOf, List<Source> sources,
                  Map<String,Object> data, String error, boolean cached)
```

工厂方法：`ok(company, asOf, sources, data)`、`failure(company, error)`、`failure(company, error, data)`、`asCached()`。序列化用 `toMessageJson()`：省略空值，`cached=true` 时附 `note="本次会话已取过相同参数的数据，未重新请求"`。交给模型时，`web_search`、`get_news_events`、`get_announcements`、`get_market_overview` 的这段 JSON 会再包进 `<<<UNTRUSTED_DATA>>>` … `<<<END_UNTRUSTED_DATA>>>`（`UntrustedData.fence`）；运行记录里的 raw 仍是未包边界的 JSON。

### 3.2 工具实现

```java
interface ResearchTool {
    ToolSchema schema();
    ToolResult execute(Map<String,Object> arguments, String defaultCompany);
}
```

- schema 单一来源：`core/src/main/resources/tool-schemas.json`，由 `tools/golden/gen_golden.py` 从 Python `assistant.tools.schemas()` 生成，**禁止手改**。例外是 Python 侧不存在的 Java 新工具：`web_search`（第 34 条）、4 个交易工具（第 35–38 条）与 `screen_stocks`（第 39 条），只能手工追加，`ToolSchemasTest` 里有注明。
- Python 的 32 个工具保持原有相对顺序：`resolve_company`、`get_company_profile`、`get_finance`、`get_financial_history`、`get_segments`、`get_management`、`get_shareholders`、`get_peers`、`get_dividends`、`get_insider_trades`、`get_buybacks`、`get_lockup_expiries`、`get_pledges`、`get_earnings_forecasts`、`get_institutional_research`、`get_research_notes`、`get_analyst_views`、`get_announcements`、`get_valuation`、`calc_valuation`、`get_market_overview`、`get_news_events`、`get_sector_rotation`、`screen_candidates`、`build_strategy_plan`、`save_daily_judgment`、`review_research_reports`、`list_research_memory`、`read_research_memory`、`append_research_record`、`update_research_record`、`record_conclusion_change`（32 个）。Java 新增的 `screen_stocks` 注册在 `screen_candidates` 之后，`web_search` 追加在末尾；`ToolSchemaParityTest` 只按名称逐字段校验这 32 个，不要求注册表与 Python 列表等长。
- `load_skill` 只是 `tool-schemas.json` 里的 schema，没有 Java 执行类；实际执行由 AgentScope 的 `SkillLoadTool` 提供，模型侧名字是 `load_skill_through_path`（`AgentEngine` 的 `UNCACHED_TOOLS` 仍按 Python 名 `load_skill` 屏蔽缓存）。
- `web_search`：`query` 必填、`count` 默认 5 钳到 1..10；百度千帆优先（`BAIDU_API_KEY`），任何失败回落 DeepSeek Search（`DEEPSEEK_API_KEY`）。结果归一成 `{title,url,snippet,content,date,site}`，每条生成 `web:<query-hash>:<n>` 的可引用 source；`content` 截断到 1000 字。`web_search` 在 `UNCACHED_TOOLS` 里。前端靠 source id 的 `web:` 前缀把这类引用标成「网页」（来源列表、悬停卡、来源详情侧栏），点正文角标直接新标签打开原文；改前缀会丢标记和跳转。
- 交易工具（Python 侧没有，schema 手写追加在 `tool-schemas.json` 末尾）：`get_trading_state`（读当日账户/计划/成交/复盘，有 `date` 参数）、`save_trade_plan`（`trade_date`、`phase`=pre_market/midday、`notes`、`items[]`，BUY 必须 `stop_loss < trigger_price < take_profit`）、`save_trading_journal`（`phase`、`summary`、`lessons`、`changes`）、`save_trading_experience`（`content` 全文，≤20000 字符，只在收盘阶段可用，整篇覆盖写 `var/trading/experience.md`）。只进 `tradingToolRegistry`（聊天 34 + 4），聊天的 `toolRegistry` 不含它们。
- `screen_stocks`（Python 侧没有，schema 手写第 39 条）：`filters[]`（≤10，全部 AND）、`sort[]`（≤3，`order` 缺省 `desc`，null 排最后、同 null 按下一键、全等按代码升序）、`limit`（1..50，默认 20）。`field` 支持 17 个筛选字段、16 个排序字段（`boards` 除外），`boards` 只支持 `in`；未知字段/操作符整次失败并列出合法值。不传 `filters` 时透传 `screen_candidates` 并标 `mode=quant`（limit 钳到 3..30）。行情来自每日快照，`as_of` 为上一交易日收盘；每只候选附 `quote:<code>:<trade_date>`，有财务时再附 `finance:<code>:<report_date>`。

### 3.3 参数与钳位

| 工具 | 参数（* = 必填） | 默认/钳位 |
| --- | --- | --- |
| `resolve_company` | `name_or_code*` | — |
| `get_company_profile` | `company` | — |
| `get_finance` | `company` | — |
| `get_financial_history` | `years`, `company` | 10，1..10 |
| `get_segments` | `years`, `company` | 5，1..10 |
| `get_management` | `resume_chars`, `company` | 300，0..2000 |
| `get_shareholders` | `periods`, `company` | 8，1..10 |
| `get_peers` | `limit`, `company` | 8，3..20 |
| `get_dividends` | `years`, `company` | 10，1..20 |
| `get_insider_trades` | `years`, `company` | 3，1..10 |
| `get_buybacks` | `years`, `company` | 5，1..10 |
| `get_lockup_expiries` | `years`, `ahead_months`, `company` | 3，1..10；12，0..36 |
| `get_pledges` | `years`, `company` | 3，1..10 |
| `get_earnings_forecasts` | `years`, `company` | 3，1..10 |
| `get_institutional_research` | `years`, `company` | 3，1..10 |
| `get_research_notes` | `events`, `years`, `max_chars`, `company` | 3，1..10；3，1..10；12000，3000..40000 |
| `get_analyst_views` | `days`, `company` | 365，30..730 |
| `get_announcements` | `days`, `company` | 180，1..365 |
| `get_valuation` | `company` | — |
| `calc_valuation` | `mode*`（check/scenario/terminal）+ `price`、`base_value`、`base_label`、`growth_pct[3]`、`exit_pe[3]`、`years`、`roic_pct`、`terminal_g_pct`、`discount_rate_pct`、`company` | scenario 需要 `base_value` + 恰好 3 个 `growth_pct`/`exit_pe`；`years` 默认 3，1..10 |
| `get_market_overview` | — | — |
| `get_news_events` | `limit` | 12，1..20 |
| `get_sector_rotation` | `limit` | 8，3..20 |
| `screen_candidates` | `limit`, `min_amount_yi` | 15，3..30；1.0，0.1..50 |
| `screen_stocks` | `filters[]`、`sort[]`、`limit` | filters ≤10 条（AND）、sort ≤3 条（`order` 缺省 `desc`）、limit 20，1..50；filters 为空时 limit 钳到 3..30 并退回量化筛选 |
| `build_strategy_plan` | `market_state`、`risk_level`、`risk_tolerance`、`position_pct`、`cash_pct`、`holdings` | — |
| `save_daily_judgment` | `strategy*`（object） | — |
| `review_research_reports` | `horizon`, `limit` | 5，1..20；20，1..60 |
| `list_research_memory` | `company` | — |
| `read_research_memory` | `section*`, `company`、`record_id`、`status`、`limit`、`offset` | limit 200，offset 0 |
| `append_research_record` | `section*`, `record*`, `company` | — |
| `update_research_record` | `section*`, `record_id*`, `patch*`, `company` | — |
| `record_conclusion_change` | `company`、`conclusion_id*`、`operation*`、`old_conclusion*`、`new_conclusion*`、`new_title`、`trigger_event*`、`trigger_date*`、`evidence_ids*`、`reason*`、`impact*`、`review_status`、`confidence`、`based_on_fact_ids`、`based_on_hypothesis_ids` | — |
| `web_search` | `query*`、`count` | 5，1..10 |

公司参数由 `CompanyTool` 统一处理：未传时用会话默认公司（大盘会话为空串）；解析失败返回 `ToolResult.failure`，文案如「没有找到「X」」。

### 3.4 错误语义

- 未知工具：`ToolResult.failure(null, "未知工具：" + name)`（先做 company 类型校验）。
- 工具抛 `RuntimeException`：`ToolResult.failure(null, message)`。
- 工具参数校验失败（流程层）：`AgentEngine` 补一条「工具调用失败：参数校验未通过或工具未执行」的 trace 与 stage。

## 4. 端口契约（`core.port`）

`core` 只定义接口，`data`/`app` 提供实现（见 `MODULE_DETAILS.md`）。要点：

| 端口 | 关键方法 | 说明 |
| --- | --- | --- |
| `CompanyDirectory` | `byCode`、`byName`、`all` | 公司目录，路由与工具共用 |
| `ConversationRepository` | `create`、`find`、`recent`、`messages`、`append`、`updateUsage`、`delete` | 会话持久化 |
| `RunStore` | `write`、`read`、`deleteAll` | 运行原文 |
| `CompanyProfilePort` / `FinancePort` / `FinancialHistoryPort` / `SegmentPort` / `PeerPort` / `ValuationPort` / `AnnouncementPort` | 各一个 `ToolResult xxx(String code, …)` | 阶段 1 数据 |
| `ManagementPort` / `ShareholderPort` / `DividendPort` / `InsiderTradePort` / `BuybackPort` / `LockupPort` / `PledgePort` / `ForecastPort` / `ResearchPort` / `ResearchNotesPort` / `AnalystViewPort` | 同上 | 阶段 2 数据 |
| `MarketPort` / `NewsPort` / `SectorPort` / `ScreenPort` / `StockScreenPort` / `StrategyPort` / `ReviewPort` / `ValuationCheckPort` | 大盘/新闻/板块/筛选/参数化筛选/策略/复盘 | 阶段 3 数据 |
| `ResearchMemoryPort` | `companies`、`company`、`detail`、`read`、`append`、`update`、`change` | 研究档案 |
| `SearchPort` | `search(query, count)` | 联网搜索：百度优先、DeepSeek 回落 |

端口统一返回 `ToolResult`，异常在适配器内转成 `failure`，不向 Agent 外抛（`ToolRegistry` 兜底除外）。

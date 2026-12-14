# 数据与数据库

## 1. 存储总览

| 存储 | 路径 | 内容 | 清理/保留 |
| --- | --- | --- | --- |
| SQLite | `${APP_DATA_DIR:./var}/app.db` | 44 张业务表（33 通用 + 9 交易 + 2 筛选）+ Flyway 历史（共 46 张） | 长期；每日备份保留 7 份 |
| 运行原文 | `${APP_DATA_DIR}/runs/<run_id>.json` | 一次问答的时间线、阶段、问题、模型 | 保留最新 200 份（按 mtime 剪枝） |
| Agent 会话状态 | `${APP_DATA_DIR}/sessions/default/**` | AgentScope `JsonFileAgentStateStore` | 删除会话时一起删 |
| Agent 工作区 | `${APP_DATA_DIR}/workspace/` | HarnessAgent 工作区 | 不清理 |
| 进程内缓存 | 各适配器 `ConcurrentHashMap` | 行情/板块/筛选/复盘的短 TTL 结果 | 重启即失；见 §5 |
| 工具结果缓存 | `core.agent.ToolCallCache` | 按会话的 `ToolResult` | 删会话时清，另有 500 会话 / 200 条每会话 / 30 分钟 TTL 上限；18 个时效性工具不入缓存 |

连接：`jdbc:sqlite:file:${APP_DATA_DIR:./var}/app.db?busy_timeout=5000&journal_mode=WAL`，Hikari `maximum-pool-size: 4`。WAL 让读和写可以并行；写冲突仍靠 `busy_timeout`，同一会话的提问在 `AskService` 里串行。

## 2. Flyway 迁移（`data/src/main/resources/db/migration/sqlite`）

| 版本 | 文件 | 表 | 关键列/约束 |
| --- | --- | --- | --- |
| V1 | `V1__conversation.sql` | `conversation`、`message` | `conversation(id INTEGER PK AUTOINCREMENT, title, primary_code, primary_name, companies, usage_json, created_at, updated_at)`；`message(conversation_id, seq, role, payload_json, created_at, PK(conversation_id,seq))`；索引 `idx_message_conversation` |
| V2 | `V2__stock.sql` | `stock` | `code PK, name NOT NULL, refreshed_at NOT NULL` |
| V3 | `V3__company_profile.sql` | `company_profile` | `code PK, name, industry, profile, scope, employees, fetched_at` |
| V4 | `V4__biz_segment.sql` | `biz_segment` | PK `(code, report_date, kind, item_name)`；`income/share/cost/profit/gross_margin/rank/fetched_at` |
| V5 | `V5__fin_tables.sql` | `fin_balance`、`fin_cashflow`、`fin_income`、`fin_metrics` | 前三张 PK `(code, report_date)`，带 `ann_date/currency/audited/statement_type/source/fetched_at`；`fin_metrics` PK `(code, report_date)` + `computed_at` |
| V6 | `V6__peers_valuation.sql` | `company_peers`、`val_history`、`val_peer` | `company_peers(code PK, data, fetched_at)`；`val_history` PK `(code,trade_date)`；`val_peer` PK `(board_code,trade_date,code)` |
| V7 | `V7__announcement.sql` | `announcement` | PK `(code, art_code)`；`notice_date/title/categories/url/fetched_at` |
| V8 | `V8__fin_disclosure.sql` | `fin_disclosure` | PK `(code, report_period)`；`first_scheduled/change_1..3/actual_date/fetched_at` |
| V9 | `V9__research_cache.sql` | 11 张缓存表 | 8 张同形表 `company_management/shareholders/dividends/insider_trades/buybacks/lockups/pledges/forecasts`（`code PK, data, fetched_at`）；`company_research(code,years PK,data,fetched_at)`；`research_notes(code,note_key PK,content,fetched_at)`；`company_reports(code,days PK,data,fetched_at)` |
| V10 | `V10__research_memory.sql` | `company_memory`、`memory_fact`、`memory_hypothesis`、`memory_conclusion`、`memory_question`、`memory_change` | 每张记忆表 `id` 自增 + `UNIQUE(code, <x>_id)`；`memory_fact` 另 `UNIQUE(code, dedupe_key)`；`memory_change` 外键指向 `memory_conclusion(code,conclusion_id)`；索引若干；触发器 `memory_change_no_update` / `memory_change_no_delete` |
| V11 | `V11__daily_reports.sql` | `daily_reports` | `trade_date PK, saved_at, payload` |
| V12 | `V12__kline_daily.sql` | `kline_daily` | PK `(code, trade_date)`，`WITHOUT ROWID`；前复权 OHLCV/额 + `fetched_at`（epoch ms）；约 41 KB/只（500 根） |
| V13 | `V13__trading.sql` | `trade_account`、`trade_position`、`trade_plan`、`trade_plan_item`、`trade_order`、`trade_journal`、`trading_phase`、`trading_tick`、`trading_equity` | 账户单行（`id=1`，现金/权益，单位分）；持仓 PK `code`；计划按 `trade_date` 一版（`version` 递增）；计划项 `status` 由条件 UPDATE `claim` 推进；`trading_phase` 每阶段一行（`phase` + `trade_date`，`status/run_id/payload_json/error`）；`trading_tick` 按 `(trade_date, checked_at)`；`trading_equity` PK `trade_date` |
| V14 | `V14__screen_snapshot.sql` | `screen_quote`、`screen_finance` | 行情 `code PK`（name/industry/price/chg_pct/amount_yi/turnover/pe/pb/total_cap_yi/trade_date/fetched_at）；财务 PK `(code, report_date)`（eps/revenue/net_profit/roe/gross_margin/revenue_yoy/profit_yoy/ocf_per_share/update_date/fetched_at）；索引 `idx_screen_finance_report(report_date)`；派生字段 `ps`/`net_margin`/`ocf_to_profit` 查询时算，不落库 |

设计文档要求「SQLite / MySQL 双方言目录」，**目前只有 `sqlite` 目录**，MySQL 迁移与 Testcontainers 属阶段 4（未实现）。

## 3. 各表由谁写、由谁读

| 表 | 写入者 | 读取者 |
| --- | --- | --- |
| `conversation` / `message` | `ConversationRepositoryImpl`（`AskService` 落用户/助手/错误消息，`updateUsage`） | `ConversationController`、`AskService`（路由读 `primaryCode`/`primaryName`）、`ContextMeter` |
| `stock` | `StockMasterSync`（每日 06:00，首次懒加载也会触发） | `StockDirectoryAdapter`、`PeerAdapter`、`ValuationAdapter` |
| `company_profile` | `CompanyProfileAdapter`（TTL 30 天，delete+insert） | 同上适配器 |
| `biz_segment` | `SegmentAdapter`（按报告期新鲜度） | 同上 |
| `fin_balance/income/cashflow/metrics` | `FinanceAdapter`（一个事务内替换四张表） | `FinanceAdapter`、`FinancialHistoryAdapter`、`DividendAdapter`、`CalcValuationAdapter` |
| `fin_disclosure` | `DisclosureSync`（东财 `RPT_PUBLIC_BS_APPOIN`，按股票代码 upsert） | `FinanceAdapter`：实际披露日晚于本地报告期时重抓财报。上游失败记 WARN，退回 7 天缓存 |
| `company_peers` | `PeerAdapter` | `PeerAdapter` |
| `val_history` / `val_peer` | `ValuationSupport`（复合主键，delete+insert 事务） | `ValuationAdapter`、`PeerAdapter`、`CalcValuationAdapter` |
| `announcement` | `AnnouncementAdapter`（upsert + 超 400 天删除） | `AnnouncementAdapter` |
| V9 缓存表 | 对应适配器经 `ResearchCacheStore` 写入 `data` JSON | 同适配器 |
| `research_notes` | `ResearchNotesAdapter` | 同适配器 |
| `memory_*` / `company_memory` | `ResearchMemoryStore`（`append` 只增，`update` 白名单，`change` 只增） | `ResearchMemoryStore`、`ResearchController`、记忆工具 |
| `daily_reports` | `DailyReportStore`（`save` 按 `trade_date` upsert） | `DailyReportStore.load`、复盘工具 |
| `kline_daily` | `KlineAdapter` 经 `KlineDailyStore`（按 `code + trade_date` upsert，一次取 500 根） | `KlineDailyStore.load`、日 K 面板 |
| `trade_*` / `trading_*`（V13） | `TradingRepositoryImpl`：阶段编排写计划/复盘/阶段，`TradingExecutor` 写成交/持仓/账户/tick，收盘写权益快照 | `TradingService`（上下文与复盘）、`TradingExecutor`（计划与持仓）、`TradingView`（页面；`trade_journal` 全量倒序供「复盘归档」） |
| `screen_quote` / `screen_finance`（V14） | `ScreenDataSync`（每日 15:30；行情整表替换，财务按 `(code, report_date)` upsert） | `ScreenSnapshotAdapter`（`screen_stocks` 工具；只读） |

## 4. 读写路径

### 4.1 按需抓取（典型）

```text
工具 → 端口 → 适配器的 ensure(store, cache, code, key, maxAgeHours, clock, fetch)
  1) 读缓存表：够新 → 直接用（返回 cached/stale 标记）
  2) 过期/缺失 → 调上游 → 解析 → 写回缓存
  3) 上游失败且有过期缓存 → 返回 stale 数据 + 错误说明
  4) 上游失败且无缓存 → ToolResult.failure(...)
```

`DatacenterSupport.ensure` 是这条路径的通用实现；F10/财报/公告/估值各有自己的新鲜度规则。

### 4.2 缓存 TTL 一览

| 数据 | TTL / 判据 | 代码 |
| --- | --- | --- |
| 股票主表 | 每日 06:00 + 空表懒加载（失败后 60s 冷却） | `StockMasterSync`、`StockDirectoryAdapter` |
| 公司概况 | 30 天 | `CompanyProfileAdapter.MAX_AGE_DAYS=30` |
| 主营构成 | 按预期报告期（4/30、8/31、10/31、次年 4/30）+ 落后口径 24h | `SegmentAdapter` |
| 财报三表/指标 | 7 天；某表为空时 30 分钟重试 | `FinanceAdapter.DEFAULT_CACHE_DAYS=7` |
| 公告 | 6 小时，上游保留 400 天 | `AnnouncementAdapter` |
| 同业 | 6 小时 | `PeerAdapter` / `EastmoneySupport.MAX_AGE_HOURS=6` |
| 估值历史/同业 | 6 小时 | `ValuationSupport` |
| 管理层 | 7 天（168h） | `ManagementAdapter` |
| 股东/分红/内部人/回购/解禁/质押/预告/调研 | 24 小时 | 各适配器 |
| 研报观点 | 24 小时 | `AnalystViewAdapter` |
| 调研纪要 | 30 天 | `ResearchNotesAdapter.NOTE_MAX_AGE_HOURS=720` |
| 大盘/新闻/板块/筛选/复盘（进程内） | 板块 600s、筛选 900s、复盘 900s | `SectorAdapter`、`ScreenAdapter`、`ReviewAdapter` |
| 筛选快照（落库） | 每日 15:30 同步；启动时为空或落后 >3 天补跑；查询只用最新快照，不按 TTL 过期 | `ScreenDataSync`、`ScreenSnapshotStore` |
| 工具结果（会话内） | 30 分钟 TTL，每会话最多 200 条、最多 500 个会话，LRU 淘汰；18 个时效工具不入缓存 | `ToolCallCache`、`AgentEngine.UNCACHED_TOOLS` |

## 5. 数据源矩阵

权威登记（名称、端点、缓存、延迟、许可、关闭开关）在 `DataSourceCatalog` 与 `docs/DATA_SOURCES.md`。下表只保留适配器对照。

| 数据 | 上游 | 适配器 |
| --- | --- | --- |
| 股票主表 | 东财 `push2.eastmoney.com/api/qt/clist/get`（可由 `app.stock-list-url` 改） | `StockMasterSync` |
| 公司概况 / 主营构成 | 东财 F10 `emweb.securities.eastmoney.com/PC_HSF10/*` | `CompanyProfileAdapter`、`SegmentAdapter` |
| 财报三表 | 新浪 `quotes.sina.cn` `CompanyFinanceService.getFinanceReport2022` | `FinanceAdapter` |
| 公告 | 东财 `np-anotice-stock` | `AnnouncementAdapter` |
| 分红/回购/解禁/质押/内部人/预告/调研 | 东财 `datacenter-web.eastmoney.com/api/data/v1/get`（各 `RPT_*`） | 各 `*Adapter` |
| 研报 | 东财 `reportapi.eastmoney.com/report/list` | `AnalystViewAdapter` |
| 管理层 | 同花顺 `basic.10jqka.com.cn/mapp/...` | `ManagementAdapter` |
| 股东 | 东财 F10 `ShareholderResearch/PageAjax` | `ShareholderAdapter` |
| 实时行情/指数 | 新浪 `hq.sinajs.cn` | `SinaIndexSource`、`MarketAdapter` |
| 全市场快照 | 新浪 `Market_Center.getHQNodeData`（100/页，最多 80 页） | `SinaAShareSpotSource` |
| 全市场筛选行情 | 东财 `push2.eastmoney.com/api/qt/clist/get`（`pz=100`，约 56 页） | `ScreenMarketSource` |
| 筛选财务 | 东财 `datacenter-web.eastmoney.com/api/data/v1/get`，`RPT_LICO_FN_CPD`（`pageSize=500`） | `ScreenFinanceSource` |
| 个股/指数日线 | 东财 `push2his`（不复权）、腾讯 `ifzq.gtimg.cn` | `EmStockDailySource`、`TencentTrendSource` |
| 涨跌家数 | 乐咕 `legulegu.com/stockdata/market-activity` | `LeguBreadthSource` |
| 涨停池 | 东财 `push2ex` | `LimitUpSource` |
| 行业板块 | 同花顺 `q.10jqka.com.cn` 页面分页（GBK，最多 60 页） | `ThsSectorSource` |
| 板块日线 | 同花顺 `d.10jqka.com.cn/v6/line/bk_<code>/01/last.js` | `ThsBoardHistorySource` |
| 快讯/新闻 | 财联社 `cls.cn`（签名）、东财 `np-weblist`、央视 `tv.cctv.com` | `ClsNewsSource`、`EmNewsSource`、`CctvNewsSource` |
| 海外指数 | 腾讯美股 K 线、新浪港股（GB18030） | `OverseasMarketSource` |

统一封装：`RestClientUpstreamClient` —— 直连（`ProxySelector.of(null)`）、Chrome UA、连接/读取 60s、最多 2 次尝试（仅 IOException 与 5xx 重试，4xx 不重试）、全局并发 4、退避 500ms。出站主机限定在 `UpstreamHosts`（东财、新浪、腾讯、同花顺、百度千帆、DeepSeek、央视、财联社、乐咕）；不自动跟随跳转，每一跳都重新校验主机，响应体（含 gzip 解压后）超过 16MB 即失败。`CctvNewsSource` 另外只抓 `cctv.com` 上的 http/https 链接。测试把上游指到本机时设置 `app.upstream.allow-loopback=true`，生产默认关闭。异常统一为 `UpstreamException(status, url)`，message 里的查询串会被去掉。

研究档案：来源是 `web:` / `news:` / `announcement:` / `market:news:`，或正文带不可信指令的事实，写入时强制 `verification_status=待核验`。助手的 `update_research_record` 不能把它改成已核验；用户确认走上面的 confirm 接口。交易引擎读档案时只返回已核验事实，以及依据事实全部已核验且正文没有不可信指令的结论和假设。

## 6. 研究档案

- 表：`company_memory` + 五张业务表（facts / hypotheses / conclusions / questions / changes）。
- 分节读取：`ResearchMemoryStore.read(code, section, recordId, status, limit, offset)`；未知 section 抛 `MemoryException("未知模块：…")`。
- 写入规则在 `core.research.MemoryRules`：枚举白名单、字段字节上限（单字段 20KB、单记录 50KB）、`dedupe_key` 去重、`memory_change` 只增。
- 旧库导入：`MemoryImportRunner` 读 `APP_MEMORY_IMPORT`，仅当档案为空且路径是文件时调用 `importLegacy`，用 `INSERT OR IGNORE` 逐行导入，保留 `code`、业务 id、时间戳；返回导入行数并打日志。再次导入时非空 → 跳过。
- 验收目标（设计文档）：5 家公司 / 17 事实 / 2 假设 / 3 结论 / 6 问题 / 1 变更，内容一致。`ResearchMemoryStoreTest.import_keeps_python_counts_business_ids_and_timestamps` 断言 34 行导入与 id/时间戳保留。

## 7. 运行原文（`var/runs/<run_id>.json`）

`run_id` 格式 `uuuuMMdd'T'HHmmss-` + 8 位十六进制，例如 `20261031T111246-0da539f0`。

字段（`RunRecorder`）：`version=1`、`run_id`、`conversation_id`、`question`、`model`、`started_at`、`finished_at`、`total_ms`、`rounds`、`max_rounds`、`stop_reason`（`answered` / `rounds_exhausted` / `error`）、`error`、`issues[]`、`stages[]`、`prompts[]`、`skills[]`、`tool_schemas`、`calls[]`。

`stages[]`：

- 模型：`kind:"model"`、`start_ms`、`duration_ms`、`round`、`forced`、`ttft_ms`、`prompt_tokens`、`completion_tokens`、`finish_reason`、`usage_source`（`api` / `estimate`）。
- 工具：`kind:"tool"`、`name`、`arguments`、`ok`、`cached`、`error`、`company`、`as_of`、`sources[]`、`data_chars`。

写入：先写临时文件 `.<run_id>.<pid>.tmp` 再原子移动；读取时校验 id 正则 `[0-9A-Za-z_-]{8,64}` 且不含 `..`。`prompts`/`skills`/`calls` 目前保留为空数组（已知差异）。

## 7.1 Agent 维护的交易经验（`var/trading/experience.md`）

- 不进数据库：正文是 Agent 在收盘阶段用 `save_trading_experience` 整篇覆盖写的 Markdown，上限 20000 字符（`TradingExperience.MAX_CHARS`）。
- 写入：先把旧版本复制成 `experience.md.bak`，再写 `experience.md.tmp` 并原子移动（不支持时退回 `REPLACE_EXISTING`）。
- 读取：文件不存在返回空串（页面显示空态、提示词写「暂无经验」）；`updated_at` 取文件修改时间，按 Asia/Shanghai 格式化。
- 每个阶段的提示词都会注入当前全文；盘前/午盘只读。

## 8. 备份与恢复

- `scripts/backup.sh`：`sqlite3 .backup` → `$DATA_DIR/backups/app-YYYYMMDD.db`，保留 7 份，`umask 077`。
- 恢复：停应用 → 覆盖 `$DATA_DIR/app.db` → 启动（Flyway 校验版本）。
- 运行原文与 `var/trading/experience.md` 不在备份脚本内；需要保留时自行打包 `var/runs` 与 `var/trading`。

## 9. 本机开发库现状（`var/app.db`，仅供参考）

46 张表 = 44 张业务表（33 通用 + 9 交易 + 2 筛选）+ `flyway_schema_history` + `sqlite_sequence`。有数据的表（2026-10 盘点，早于 V13/V14）：`stock` 5563、`val_history` 3456、`biz_segment` 400、`announcement` 218、`fin_balance` 88、`fin_income`/`fin_cashflow`/`fin_metrics` 各 90、`val_peer` 86、`message` 6、`conversation` 3、`company_profile` 1、`company_peers` 2、`company_memory` 1、`memory_fact` 3、`memory_conclusion` 1、`memory_question` 1；V9 缓存表、`daily_reports`、`fin_disclosure`、V13 交易表与 V14 筛选表为空（本机尚未跑过真实交易日）。这只反映本机试跑，不是验收基线。

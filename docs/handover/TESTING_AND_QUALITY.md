# 测试与质量

## 1. 怎么跑

```bash
export JAVA_HOME=/c/Users/dudu/.jdks/ms-21.0.10    # 本机已有的 JDK 21
./mvnw verify                # 编译 + 全部测试 + 打包
./mvnw -q spotless:check     # 格式检查
./mvnw -pl data -am test     # 单模块（带 -am，否则用本地旧 core jar）
./mvnw -o ...                # 离线（依赖已缓存）
```

Windows 终端输出可能是 GBK，重定向到文件后 `iconv -f gbk -t utf-8` 再读。

最近一次完整结果（2026-11-01 接入 OpenTelemetry 后）：`./mvnw verify` 通过，**core 130 / data 134 / app 81**；`spotless:check` 退出 0。交易分支整分支评审修复后（2026-11-07）：**core 191 / data 146 / app 106**；经验文档功能合入后：**core 204 / data 146 / app 107**；参数化筛选合入后（2026-11-09，HEAD）：**core 226 / data 175 / app 107**。当前本地工作区另有未提交的 `AgentEngine`/`AgentEngineTest` 改动（会话级引用注册表，`AgentEngineTest` 新增 3 个用例：续聊引用、注册表跨压缩/重启、旧会话从历史恢复），因此本地 `./mvnw verify` 显示 **core 229 / data 175 / app 107**；这 3 个用例不属于参数化筛选特性，不计入提交基线。最近一次 `spotless:check` 退出 0。新增覆盖：`StockScreenTest`（18，AND 过滤/缺值/boards/多级排序）、`ScreenStocksToolTest`（4）、`ScreenMarketSourceTest`（8）、`ScreenFinanceSourceTest`（7）、`ScreenSnapshotAdapterTest`（4）、`ScreenSnapshotStoreTest`（5）、`ScreenDataSyncTest`（5）；`ToolSchemasTest` 改为 39 条，`TradingWiringTest` 改为聊天 34 / 交易 38。此前覆盖：`TracingConfigTest`（endpoint 为空/SDK 关闭时不建 SDK、endpoint 存在时建 SDK、采样率非法回退、`/v1/traces` 只补一次）；此前 `AskControllerTest.sse_timeout_interrupts_the_background_worker`（超时取消 `FutureTask` 并中断工作线程）；此前的 `KlineAdapterTest`（腾讯优先、东财 qfq 兜底、当日缓存、收盘后刷新、全挂回退旧缓存）、`StockChartControllerTest`（days 钳位、404/502）、`DatacenterSortQueryTest`（sortTypes/sortColumns 顺序回归）、`WebSearchToolTest`、`WebSearchAdapterTest` 仍在。另有 `ToolCallCacheTest`（LRU/TTL）、`ToolMetricsTest`、`MetricsControllerTest`、`QuestionBankTest`、`VersionStampTest`、`AnswerJudgeTest`、`EvalHistoryTest`。测试数为执行数，参数化用例会展开，与 `@Test` 注解计数不完全一致。

## 2. 测试分层

| 层 | 位置 | 做法 |
| --- | --- | --- |
| 纯单元 | `core/src/test`: `citation`、`research`、`valuation`、`service`、`tool`、`run` | 无 Spring、无网络 |
| 金标准对拍 | `core/src/test/resources/golden/**` | 用 Python 版在冻结数据上生成的 JSON，逐字段比较（`ToolResultTest`、`ToolSchemaParityTest`、`ResearchScoringTest`、`SectorRotationParityTest`） |
| 上游契约 | `data/src/test` | WireMock 回放录制响应；断言解析结果与 golden 工具输出一致（只忽略 `sources[].fetched_at`） |
| 持久化 | `data/src/test`: `persistence`、`memory` | 临时 SQLite + Flyway，真库读写 |
| HTTP/SSE | `app/src/test`: `api`、`security` | `MockMvc` / 真实端口；断言事件序列、鉴权、静态资源 |
| 端到端 | `app/src/test/e2e/AskFlowTest` | `ScriptedModel` 假模型 + 真 Spring 上下文 + 真 SQLite，跑完整 `/api/ask` |
| 架构 | `app/src/test/.../ModuleBoundaryTest` | ArchUnit 四条规则（见 `ARCHITECTURE.md` §1） |

## 3. 测试清单

### core（33 类 + 2 个测试支持类，226 个用例）

| 测试类 | 用例数 | 覆盖 |
| --- | --- | --- |
| `agent/AgentEngineTest` | 16 | 流式顺序、大盘无默认公司、运行记录落盘、skill 加载、引用清洗、会话复用、缓存/不缓存、未知工具、轮次用尽、工具异常、参数校验失败 trace、失败运行记录（含失败前思考） |
| `agent/AgentPropertiesTest` | 2 | 聊天默认压缩 80k、交易引擎可配 120k |
| `agent/ToolCallCacheTest` | 7 | 会话隔离、key 规范化、cached 标记、清理范围、每会话 LRU 容量、会话数上限、TTL 过期 |
| `citation/CitationValidatorTest` | 16 | 已知/未知/重复 id、无引用数字、嵌套、裁剪、大小写、Unicode 数字、null |
| `domain/ToolResultTest` | 6 | 字段省略、cached note、失败形状、Python 数值/字符串表示、工具消息金标准 |
| `research/ResearchScoringTest` | 3 | 筛选/策略/复盘金标准 |
| `research/SectorRotationParityTest` | 1 | 板块统计/打分/驱动因素金标准 |
| `research/StockScreenTest` | 18 | AND 过滤、缺值不满足、`boards in`、6 位代码板块映射、多级排序、null 排最后、代码兜底、limit 截断、空 filters 走量化、非法字段/操作符报错文案 |
| `run/FileRunStoreTest` | 4 | 原子写读、非法 id、保留 200 份、批量删除 |
| `run/RunRecorderTest` | 8 | 阶段顺序、强制作答、错误保留、usage 来源、收尾字段、工具 stage、null ttft |
| `service/AskServiceTest` | 13 | 事件顺序、换公司、只警告、大盘会话、失败落库/运行、空消息、断连仍落库、用量、标题截断、大盘不动原会话、运行写失败 |
| `service/CompanyResolverTest` | 7 | 代码形式、精确名、默认公司、空输入、候选、未找到、错误前缀 |
| `service/ContextMeterTest` | 8 | 环形状/固定成本、估算、消息+草稿、raw 内容、无 content 的 map、阈值、比例钳位、负草稿 |
| `service/QuestionRouterTest` | 11 | 代码/名称优先级、同位置择长、大盘 vs 公司、指代保留、切换、不重复切换、纯文本保留 |
| `tool/ToolMetricsTest` | 5 | 空快照、计数与近秩百分位、仅用最近样本、负耗时钳零、按工具名排序 |
| `tool/ToolRegistryTest` | 19 | schema 顺序、未知工具、默认公司/显式公司/解析失败、端口异常、非字符串 company、null 参数、重复/null 工具、参数钳位、执行统计（含失败） |
| `tool/ToolSchemaParityTest` | 2 | 与 Python schema 逐字段一致；Python 32 个注册顺序一致 |
| `tool/ToolSchemasTest` | 2 | 39 条 schema 可加载（含 4 个交易工具与 `screen_stocks`）；未知名称抛错 |
| `tool/ScreenStocksToolTest` | 4 | 空 filters 透传量化并标 `mode=quant`、参数钳位、格式错误、schema 注册 |
| `tool/WebSearchToolTest` | 3 | 空 query 拒绝、去空白、count 钳到 1..10 |
| `valuation/ValuationMathTest` | 3 | 非法增长/ROIC、Decimal 算术参照 |
| `trading/TradingRulesTest` | 7 | 佣金/印花税/整手、T+1、限价与止损止盈触发、成本与已实现盈亏、权益/当日盈亏 |
| `trading/MarketSessionTest` | 1 | 连续竞价时段与补跑窗口 |
| `trading/TradingDayGateTest` | 4 | 昨日报价=未确认、今日报价=交易日并缓存、已标休市、上游异常不误判休市 |
| `trading/TradingExecutorTest` | 11 | 限价买入、止损/止盈卖出、T+1 可卖、资金/持仓上限、20% 上限按最新报价估值、整手与重复 claim、过期委托、tick 落库节流 |
| `trading/TradingServiceTest` | 8 | 盘前必须提交计划、午盘/收盘复盘、复盘缺失不提交暂存计划、收盘权益快照先写、引擎失败落 ERROR、run 记录 |
| `trading/TradingViewTest` | 9 | 空态不探测上游、历史日读快照、当日优先级、未知阶段 404 语义、复盘归档带日期与引用、经验文档正文与更新时间/首次收盘前为空 |
| `trading/TradingExperienceTest` | 4 | 缺文件读空且不建目录、保存建目录并可读回、覆盖保留 `.bak`、空/超长拒绝且不动原文件 |
| `trading/PhasePromptTest` | 3 | 经验注入每个阶段、空经验写「暂无经验」、收盘要求合并并调 `save_trading_experience` |
| `tool/GetTradingStateToolTest` | 4 | 当日/指定日、无数据、日盈亏基准取本日之前快照 |
| `tool/SaveTradePlanToolTest` | 11 | 参数校验、BUY 止损<限价<止盈、整手、午盘不能新增 BUY、暂存与落库时机 |
| `tool/SaveTradingJournalToolTest` | 3 | 阶段必填、正文落库、缺阶段拒绝 |
| `tool/SaveTradingExperienceToolTest` | 3 | 仅收盘阶段可用、成功写入并返回字节与更新时间、空/超长失败 |

`ScriptedModel`（无 `@Test`）是测试用假模型：按脚本返回文本/工具调用，并记录收到的消息，供 Agent 循环类测试使用；`TradingToolTestSupport` 是交易工具测试的共用请求构造。

### data（38 类，175 个执行用例）

| 测试类 | 用例数 | 覆盖 |
| --- | --- | --- |
| `StockDirectoryAdapterTest` | 11 | 代码/名称解析、前后缀、懒加载、幂等刷新、畸形/空 200/WAF 响应、60s 冷却、3 个 golden |
| `eastmoney/DatacenterSortQueryTest` | 6 | 预报/质押/解禁/高管/调研/回购的 `sortTypes`、`sortColumns` 参数顺序（对调时上游只回「-1 参数校验失败」） |
| `eastmoney/AnnouncementAdapterTest` | 11 | 2 golden、天数钳位/排序、空/新鲜空失败、截断、5xx 缓存回退、坏时间戳、坏日期行、缓存/重抓页停止、回滚、迁移列一致性 |
| `eastmoney/ValuationAdapterTest` | 5 | 2 golden、上一交易日回退、取数/落库列、重复 key、空 payload 失败 |
| `eastmoney/PeerAdapterTest` | 3 | 2 golden、排名/中位数稳定、迁移列一致性 |
| `eastmoney/DividendAdapterTest` | 3 | golden、无缓存回退上游错误、空分红行 |
| `eastmoney/{AnalystView,Buyback,Forecast,InsiderTrade,Lockup,Management,Pledge,Research,ResearchNotes,Shareholder}AdapterTest` | 各 1（10 个类） | 各自 golden 回放 |
| `eastmoney/CalcValuationGoldenTest` | 1 | 三种 mode 对 golden |
| `f10/CompanyProfileAdapterTest` | 5 | 5 个 golden、HTML/空失败、null 字段替换、30 天过期、迁移列一致性 |
| `f10/SegmentAdapterTest` | 16 | 5/3 年 golden、历史顺序、HTML 失败、落后口径 24h、回滚、行业回退、仅地区缓存、报告期截止日参数化 |
| `finance/FinanceAdapterTest` | 10 | 5 个 golden、短趋势窗口、披露触发刷新、空表 30 分钟重试、迁移一致性、部分缺表、HTML 失败、幂等、回滚、指标一致性 |
| `finance/FinancialHistoryAdapterTest` | 1 | 默认与 5 年 golden |
| `market/KlineAdapterTest` | 4 | 腾讯 `qfqday` 优先并落库、同日二次读取零请求、东财 `fqt=1` 兜底、15:00 后刷新、两家全挂返回旧缓存 |
| `market/MarketAdapterTest` | 12 | 新浪指数、腾讯手数、乐咕、同花顺板块、涨停、财联社时间、分类 golden、overview/as_of、时钟 session、部分失败、全失败、端口委派 |
| `market/NewsSectorAdapterTest` | 4 | 新闻 golden、央视清洗、缺源容忍、板块排名/缺历史 |
| `memory/ResearchMemoryStoreTest` | 5 | 旧库导入计数/id/时间戳、幂等导入、重复事实、并发重复事实、未知 section/缺公司 |
| `persistence/ConversationRepositoryTest` | 6 | 往返、搜索/排序、有序消息扁平化、级联删除、坏 payload 跳过、新库 schema |
| `persistence/DailyReportStoreTest` | 4 | 同日覆盖、最新优先、缺 trade_date 拒绝、坏 payload 跳过 |
| `persistence/ResearchCacheStoreTest` | 3 | 只按 code 的往返/覆盖、带 key 表、notes key |
| `persistence/TradingRepositoryImplTest` | 8 | 账户/持仓/计划项往返、条件 claim 只成交一次、过期委托、阶段 upsert 与启动清理、tick/权益快照、新建库 schema |
| `market/SinaStockQuoteAdapterTest` | 4 | 33 字段解析、停牌/缺字段、批量代码、上游失败 |
| `adapter/search/WebSearchAdapterTest` | 5 | 百度成功、429 回落 DeepSeek、无百度 key 直连 DS、两家都失败、无 key 报错 |
| `eastmoney/ScreenMarketSourceTest` | 8 | 分页直到 total、金额/市值换算、`f124` 换算 `trade_date`、`"-"` 转 null、分页中途失败抛错 |
| `eastmoney/ScreenFinanceSourceTest` | 7 | 报告期选择（4 季 + 4 年报去重）、分页、只留 A 股、同代码取最新 `UPDATE_DATE`、缺列解析 |
| `eastmoney/ScreenSnapshotAdapterTest` | 4 | 空行情表失败提示、只有行情时可查、需要财务且财务为空时失败、`as_of` 与 sources |
| `persistence/ScreenSnapshotStoreTest` | 5 | 行情整表替换删除旧代码、财务按 `(code, report_date)` upsert、`latestTradeDate/latestFetchedAt` |
| `sync/ScreenDataSyncTest` | 5 | 一次同步写两表、行情失败不动库、单期财务失败继续、启动补跑 >3 天、`sync-enabled=false` 不打上游 |
| `upstream/RecordedFixtureTest` | 2 | 118 个录制映射可回放解码；56 页股票列表覆盖全 A 股 |
| `upstream/UpstreamClientTest` | 7 | 字符集、500 重试、404 不重试、查询串/头脱敏、信号量不死锁、UTF-8 默认 |

### app（25 类，107 个用例；另有 `LiveSkillSmoke`、`QuestionBankEval` 默认不跑）

| 测试类 | 用例数 | 覆盖 |
| --- | --- | --- |
| `api/ConversationControllerTest` | 10 | 列表字段、详情去 raw/trace_count、404、证据最后匹配/null/400、run id 校验/路径穿越/no-store、删除级联 |
| `security/TokenAuthTest` | 9 | 401 JSON、不建会话、错 token、Unicode 头、正确 token、公开静态页/health、管理端口 health、空白/非 ASCII 启动失败 |
| `e2e/AskFlowTest` | 5 | 完整 SSE + 落库 + 回放；重启后读回；运行详情工具阶段；管理层 skill→工具；大盘 skill→取数 |
| `api/AskControllerTest` | 5 | 空问题 400、state/text/done + 落库、断连不中断落库、SSE 超时中断后台线程、引擎错误带 run 并落库 |
| `api/SseWriterTest` | 4 | 帧格式、中文不转义、JSR-310 ISO、断连吞异常 |
| `api/AuditLogFilterTest` | 5 | 成功请求字段、401 标 `auth=missing/invalid`、异常记录 failure、非 `/api` 不记录、`/api/metrics` 轮询不记审计 |
| `api/MetricsControllerTest` | 1 | 系统内存/CPU 与工具统计字段齐全 |
| `api/StockChartControllerTest` | 3 | days 钳位 20..500/非法回 120、非六位代码 404、上游异常 502 带消息 |
| `eval/QuestionBankTest` | 4 | 20 题数量/唯一性、公司与 skill 存在、期望工具已注册、facts 与 golden 冻结值一致 |
| `eval/VersionStampTest` | 5 | prompt 哈希与换行归一、逐 skill 哈希、dataset/tools 哈希、git 版本、真实技能目录 |
| `eval/AnswerJudgeTest` | 4 | 从围栏/闲聊中抽取 JSON、总分与 pass 判定、单项低分转 review、越界分数拒绝 |
| `eval/EvalHistoryTest` | 3 | 通过/分数变化与回归/改善列表、只比较两边都有的题、双侧无 judge 不算变化 |
| `api/MemoryApiTest` | 4 | 导入公司列表、详情分节/计数、分节分页、坏 section/code |
| `SkillContentTest` | 3 | skill 正文与 Python 快照一致、frontmatter name 与目录一致、引用的工具存在 |
| `api/AskStreamAuthTest` | 2 | 带令牌异步流派 200 全量；无令牌 401 |
| `api/AskControllerUnavailableTest` | 1 | 缺 key 干净报错 |
| `HealthControllerTest` | 1 | `/health` 免令牌 |
| `AssistantWiringTest` | 1 | Bean 齐全、`/api/ask` 接真 `AskService` |
| `AssistantEngineLiveBeanTest` | 1 | 有 key 时建真引擎 |
| `AssistantEngineFallbackTest` | 1 | 缺 key 时 `UnavailableEngine` |
| `config/TracingConfigTest` | 5 | endpoint 为空/`OTEL_SDK_DISABLED=true` 不建 SDK、endpoint 存在建 SDK、采样率非法回退、`/v1/traces` 只补一次 |
| `ModuleBoundaryTest` | 4 个 `@ArchTest` | `core` 不依赖 data/app、`data` 不依赖 app、`core` 无 Web/MyBatis/JDBC、AgentScope 限于 `core.agent` |
| `api/TradingControllerTest` | 7 | state/dates/equity JSON、未知阶段 404、复盘归档默认/指定条数、经验文档正文与更新时间、SSE 首帧心跳 |
| `trading/TradingSchedulerTest` | 15 | 非交易日不跑、09:45 未确认标休市、未确认时每个窗口重探、盘前失败只重试一次且按天重置、盘中时段与门禁、报价失败退避、启动补跑（含失败后补跑）、阶段不重叠、收盘先作废再复盘、启动清理 RUNNING |
| `TradingWiringTest` | 4 | 聊天 34 / 交易 38 个工具、交易引擎使用 `trading.md`、交易时钟固定 Asia/Shanghai、调度/视图/广播 bean 齐全且默认配置正确 |

## 4. 夹具与金标准

### 4.1 目录

| 路径 | 内容 | 生成方式 |
| --- | --- | --- |
| `core/src/test/resources/golden/tools/*.json` | 99 个工具输出黄金（`<tool>__<code>__<args-hash>.json`） | `tools/golden/gen_golden.py` |
| `core/src/test/resources/golden/rows/*.json` | 102 个数据库行黄金 | 同上 |
| `core/src/test/resources/golden/{tool-messages,screening,strategy,review,sector_rotation,market_state,news_events}.json` | 结构/场景金标准 | 同上 |
| `core/src/main/resources/tool-schemas.json` | 39 条工具 schema（`web_search`、4 个交易工具与 `screen_stocks` 手工追加） | 同上（**生成物，不改手写**；Java 独有工具除外） |
| `core/src/test/resources/fixtures/stock-snapshot.db` | 冻结行情/财报库（5 家公司） | 同上 |
| `core/src/test/resources/fixtures/research-memory.db` | 旧研究档案样本 | 从 Python 库复制 |
| `core/src/test/resources/skills-python/*.md` | 14 个 skill 快照（`business_model` 无快照）；`stock_screening.md` 额外包含 Java 独有的 `screen_stocks` 用法，其余与 Python 原文逐字一致 | 从 `assistant/skills.py` 导出 |
| `data/src/test/resources/wiremock/{eastmoney,market,sina}` | 82 / 21 / 15 个映射 | `tools/fixtures/record.py` |

生成脚本需要 Python 仓在 `D:/Programming/PythonProject`（可用 `--repo` 覆盖），会 monkey-patch 网络、强制缓存过期、固定 `GOLDEN_AS_OF="2026-10-30"`。任何工具抛错或 `ok` 不一致时脚本非零退出。

### 4.2 金标准覆盖缺口（README 已记）

- `get_research_notes` 只有 2 家公司。
- `601318` 在 8 张缓存表里没有数据；`600600`/`601606` 缺回购；`600600`/`601318` 缺限售解禁；`601606` 缺内部人交易。
- 换一家公司回放时可能取不到数据——这是快照缺口，不是取数错误。

### 4.3 可选：真实链路 skill 路由冒烟

`app/src/test/java/com/investmentresearch/app/e2e/LiveSkillSmoke.java`。类名不带 `Test`，默认 `mvn verify` 不执行；需要 `LIVE_SMOKE=1` 和真实 `DEEPSEEK_API_KEY`：

```bash
LIVE_SMOKE=1 ./mvnw -pl app -am test -Dtest=LiveSkillSmoke -Dsurefire.failIfNoSpecifiedTests=false
```

用三个问题（商业模式 / 经营历史 / 估值）各问一次真实模型，从 AgentScope 会话状态 `sessions/default/<id>/agent_state.json` 读出实际加载的 `skillId`，断言目标 skill 在列；不比对回答文本（上游数据和模型措辞每天变）。摘要写 `app/target/live-smoke/skills-latest.json`，便于改 prompt/skill 前后 diff。成本约 2 分钟、3 次真实问答，会访问真实上游。

### 4.4 评测题库与版本戳

`eval/questions.json` 是 20 道固定题（5 家冻结公司 × 4 类问题），由 `QuestionBankTest` 校验；`VersionStamp` 生成 `agent_version` / `prompt_version` / `skills_version` / `tools_version` / `dataset_version` 五个版本身份。

执行器 `app/src/test/java/.../eval/QuestionBankEval.java` 逐题调用真实模型，断言 skill 已加载、期望工具成功调用、无失败工具、关键事实与本次工具结果一致、无未知引用，报告写 `eval/results/<agent_version>-<prompt_version>.json`（git 忽略）。类名不带 `Test`，默认不跑，需 `LIVE_EVAL=1` + key：

```bash
LIVE_EVAL=1 ./mvnw -pl app -am test -Dtest=QuestionBankEval -Dsurefire.failIfNoSpecifiedTests=false -Deval.limit=3
```

LLM Judge 按 `eval/judge-prompt.md` 打 grounding/coverage/reasoning/clarity 四项分，分数只进报告（模型评审有噪声），`verdict=review` 的样本留给人工复核。每次运行自动找同题库、不同版本配置的上一份报告做对比，结果写在报告的 `baseline`/`delta` 里。字段与维护方式见 `eval/README.md`。

本地默认要求零失败；传 `-Deval.min-pass-rate=0.9 -Deval.min-judge-average=3.8` 时改为阈值门禁（CI 用这两个值），报告先落盘再判定，失败也能看详情。

## 5. 质量门禁

| 门禁 | 命令/机制 | 现状 |
| --- | --- | --- |
| 编译 | `mvn verify` | Java 21，`-Werror` 未启用 |
| 测试 | Surefire 3.5.2 | 全绿 |
| 格式 | Spotless 2.44.2：UNIX 换行、去未用 import、去尾空白、文件末尾换行 | `spotless:check` 通过 |
| 架构 | ArchUnit 1.5.1 | 4 条规则 |
| Schema 一致性 | `ToolSchemaParityTest` | 与 Python 逐字段 |
| CI（提交/PR） | `.github/workflows/ci.yml` | `./mvnw verify` + `spotless:check`，push `main`/`feat/**` 与所有 PR |
| CI（评测） | `.github/workflows/eval.yml` | 仅改动 prompt/skill/工具/题库/agent 的 PR、push 到 main 或手动触发；需仓库 secret `DEEPSEEK_API_KEY`，缺 key 跳过；通过率 < 90% 或 Judge 均分 < 3.8 判失败；报告作为 artifact 保存并写 job summary |
| 合并拦截 | GitHub 分支保护 | **需手工配置**：把 `verify`、`eval` 设为 required status checks |

## 6. 测试风险与缺口

1. **上游只测回放，不测真实网络**：所有适配器验证的是「录下来的响应能解析」，接口改版、反爬、限流都没有自动化兜底。交接后应先跑一次真实链路的 smoke；目前可选的只有 §4.3 的 `LiveSkillSmoke`（覆盖 skill 路由，不覆盖取数与回答质量）。
2. **金标准是快照，不是等价证明**：Python 侧行为若有 bug，Java 照抄也算「一致」；反过来 Python 未覆盖的分支，Java 没有对照。
3. **并发只覆盖研究档案写入**：`ResearchMemoryStoreTest.concurrent_appends...`；上游并发、SSE 并发、SQLite 写并发没有压力测试。
4. **无 MySQL 验证**：迁移目录只有 SQLite，设计文档中的 Testcontainers 计划未落地。
5. **前端无自动化测试**：`app.js` 只被 HTTP 层的 `test-web` 占位影响，交互逻辑靠人工。
6. **模型回答不可复现**：`ScriptedModel` 只验证循环与事件，不验证回答质量；设计文档要求人工抽检 3–5 家公司。
7. **`MarketAdapterTest.startStubbed` 重复启动 WireMock 且只停最后一个**（评审已记录为延期 minor），长期跑可能泄漏端口/线程。
8. **Qt/无**：本项目没有 Qt，不存在 Python 仓的 139 退出码问题。

## 7. 建议的交接验证顺序

```bash
export JAVA_HOME=/c/Users/dudu/.jdks/ms-21.0.10
./mvnw verify && ./mvnw spotless:check          # 本地全绿基线
# 起服务（需真实 key 才能测模型）
APP_API_TOKEN=... DEEPSEEK_API_KEY=... java -jar app/target/app-0.1.0-SNAPSHOT.jar
APP_API_TOKEN=... bash scripts/smoke.sh         # 4 项 HTTP 断言
# 浏览器提问「东鹏饮料靠什么赚钱」，检查 [[profile:605499]] 等引用与运行详情
```

真实模型链路**没有自动化覆盖**，必须人工跑一次；离线环境无法代跑。

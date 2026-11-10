# 目录指南

根目录 `D:\Programming\investment-research`。规模：主代码 271 个 Java 文件（core 151 / data 99 / app 21），测试 35+40+29 个文件。统计口径为 `find ... -name '*.java' | wc -l`。

## 1. 顶层

| 路径 | 作用 | 备注 |
| --- | --- | --- |
| `pom.xml` | 父 POM | Java 21、依赖版本、Spotless、Surefire、模块 `core`/`data`/`app` |
| `mvnw`、`mvnw.cmd`、`.mvn/` | Maven Wrapper | 本机离线构建用 `./mvnw -o` |
| `core/` | 领域与编排 | 不依赖 Web/DB/框架实现 |
| `data/` | 上游适配器 + 持久化 + 迁移 | 实现 `core.port` |
| `app/` | Spring Boot 入口 | Controller、SSE、安全、Bean 装配 |
| `frontend/` | 静态页面 | 由 `app` 直接托管，无构建步骤 |
| `skills/` | 15 个 `<name>/SKILL.md` | AgentScope `FileSystemSkillRepository` 扫描 |
| `tools/fixtures/record.py` | 录制真实上游响应 → WireMock 映射 | 需联网；输出 `data/src/test/resources/wiremock` |
| `tools/golden/gen_golden.py` | 从 Python 仓生成金标准与工具 schema | 输出 `core/src/test/resources/golden/*`、`core/src/main/resources/tool-schemas.json` |
| `scripts/smoke.sh` | 部署冒烟（4 项断言） | 需要 `APP_API_TOKEN` |
| `scripts/backup.sh` | SQLite 一致性备份，保留 7 份 | `DATA_DIR` 可覆盖 |
| `Dockerfile` | 两阶段构建、非 root、HEALTHCHECK 8081 | — |
| `compose.yaml` | `app` 服务 + `future` profile | 只发布 80:8080 |
| `.env.example` | 三个环境变量占位 | 无真实值 |
| `.gitignore` | 忽略 `target/`、`.env`、`*.db`、`var/`、`.agentscope/` | 例外：`core/src/test/resources/fixtures/*.db` |
| `README.md` | 面向使用者的运行/部署说明 | 与本文档集互补 |
| `var/` | 本地运行数据（git 忽略） | `app.db`、`runs/`、`sessions/`、`workspace/` |
| `docs/handover/` | 本文档集 | — |
| `.superpowers/sdd/` | 阶段 0–1 / 阶段 3 的执行台账与评审包（git 忽略） | 决策记录，只在本地 |

## 2. `core/`（151 文件）

| 包 | 类 | 职责 |
| --- | --- | --- |
| `core/agent` | `AgentEngine`、`AgentFactory`、`AgentProperties`、`AskResult`、`AssistantEngine`、`EngineFailure`、`StreamListener`、`ToolCallCache`、`ToolEvent` | HarnessAgent 装配、一次问答的流式事件映射、工具缓存、运行记录接线 |
| `core/citation` | `CitationValidator`、`CitationCheck` | `[[source-id]]` 校验、未知 id 替换、无引用数字告警 |
| `core/domain` | `Conversation`、`Source`、`StockRef`、`StoredMessage`、`ToolResult`、`ToolSchema`、`TraceStep` | 纯数据 record |
| `core/domain/screen` | `ScreenFilter`、`ScreenSort`、`ScreenQuote`、`ScreenFinance`、`StockScreenQuery` | 参数化筛选的条件/排序/行模型 |
| `core/port` | 34 个接口 | 公司目录、会话仓库、运行存储、各类数据端口（含 `StockScreenPort`） |
| `core/research` | `MarketState`、`MemoryRules`、`MemoryException`、`NewsEvents`、`Review`、`Screening`、`StockScreen`、`SectorRotation`、`Strategy` | 与 Python 对齐的纯计算规则；`StockScreen` 是纯过滤/排序 |
| `core/run` | `FileRunStore`、`RunRecord`、`RunRecorder`、`RunSummary` | 运行原文生成与落盘 |
| `core/service` | `AskService`、`CompanyResolver`、`ContextMeter`、`EventSink`、`QuestionRouter`、`ResolvedCompany`、`Route` | 路由、编排、上下文占用 |
| `core/tool` | 34 个聊天工具（含 Java 新增的 `WebSearchTool`、`ScreenStocksTool`）+ 4 个交易工具（`GetTradingStateTool`、`SaveTradePlanTool`、`SaveTradingJournalTool`、`SaveTradingExperienceTool`）+ `ToolRegistry`、`ToolSchemas`、`ToolMetrics`、`ResearchTool`、`CompanyTool`、`ToolArguments`、`MemoryToolSupport` | 模型可调用的工具与执行统计 |
| `core/valuation` | `ValuationMath`、`ValuationInputError` | Decimal 估值计算 |
| `core/trading` | `TradingRules`、`MarketSession`、`TradingService`、`TradingExecutor`、`TradingDayGate`、`TradingContext`、`TradingView`、`QuoteCache`、`TradingExperience`、`PhasePrompt` + `core/domain/trade/*` | 模拟交易规则、阶段编排、盘中成交、交易日门禁、页面视图、长期经验文档 |

资源：`core/src/main/resources/tool-schemas.json`（39 条 schema：`load_skill` + Python 32 个 + `web_search` + 4 个交易工具 + `screen_stocks`；后三类是手工追加）、`prompts/system.md`（聊天）、`prompts/trading.md`（交易 Agent）。

## 3. `data/`（99 文件，约 19.9k 行）

| 包 | 类 | 职责 |
| --- | --- | --- |
| `data/adapter` | `StockDirectoryAdapter` | 公司目录，懒加载股票主表 |
| `data/adapter/eastmoney` | 21 个类 | 16 个适配器（东财 datacenter/F10/研报/估值 + `ScreenSnapshotAdapter`）+ 2 个筛选数据源（`ScreenMarketSource`、`ScreenFinanceSource`）+ `EastmoneySupport`、`DatacenterSupport`、`ValuationSupport` |
| `data/adapter/f10` | `CompanyProfileAdapter`、`SegmentAdapter`、`F10Support` | 东财 F10 概况/主营构成 |
| `data/adapter/finance` | `FinanceAdapter`、`FinancialHistoryAdapter`、`FinanceSnapshot`、`FinanceMetrics`、`FinanceStatements`、`FinanceSupport`、`FinanceException` | 新浪财报三表 → 快照/趋势 |
| `data/adapter/market` | 22 个类 | 8 个适配器（大盘、新闻、板块、选股、策略、复盘、日 K、个股实时报价 `SinaStockQuoteAdapter`）+ 13 个新闻/行情源 + `MarketSupport` |
| `data/adapter/memory` | `ResearchMemoryStore` | 研究档案读写与旧库导入 |
| `data/adapter/search` | `WebSearchAdapter` | 联网搜索：百度千帆优先、DeepSeek 回落 |
| `data/config` | `UpstreamConfig`、`MybatisPlusConfig` | RestClient 与 Mapper 扫描 |
| `data/persistence` | 34 个类 | MyBatis 实体/Mapper、`ConversationRepositoryImpl`、`TradingRepositoryImpl`、`ResearchCache`/`ResearchCacheStore`、`DailyReportStore`、`KlineDailyStore`、`ScreenSnapshotStore` |
| `data/sync` | `StockMasterSync`、`ScreenDataSync` | 每日 06:00 刷新股票主表；每日 15:30 同步筛选行情/财务快照（启动补跑） |
| `data/upstream` | `UpstreamClient`、`RestClientUpstreamClient`、`UpstreamException` | 统一 HTTP（禁代理、UA、60s、2 次、并发 4） |
| `data/src/main/resources/db/migration/sqlite` | `V1`–`V14` | Flyway 迁移 |

## 4. `app/`（21 文件，约 2.0k 行）

| 包 | 类 | 职责 |
| --- | --- | --- |
| `app` | `Application` | 启动；创建 `APP_DATA_DIR`；`@EnableScheduling` |
| `app/api` | `AskController`、`ConversationController`、`ResearchController`、`StockChartController`、`TradingController`、`MetricsController`、`HealthController`、`SseWriter`、`ApiConfig` | HTTP/SSE |
| `app/config` | `AssistantConfig`、`TradingConfig`、`TradingProperties`、`MemoryImportRunner`、`TracingConfig` | 全部 Bean 装配、交易配置、旧档案导入、OTel SDK（按需） |
| `app/trading` | `TradingScheduler`、`TradingBroadcaster` | 交易调度（阶段/tick/补跑）与交易 SSE 广播 |
| `app/security` | `SecurityConfig`、`TokenAuthFilter`、`ApiTokenProperties` | 令牌鉴权 |

资源：`app/src/main/resources/application.yml`。

## 5. 测试目录

| 路径 | 内容 |
| --- | --- |
| `core/src/test/java/.../{agent,citation,domain,research,run,service,tool,trading,valuation}` | 33 个测试类 + `ScriptedModel`、`TradingToolTestSupport` |
| `data/src/test/java/.../{adapter,eastmoney,f10,finance,market,memory,persistence,sync,upstream}` | 38 个测试类 + `EastmoneyTestSupport`、`F10TestSupport` |
| `app/src/test/java/.../{api,e2e,security,trading}` | 25 个测试类（含 `ModuleBoundaryTest`（ArchUnit）、`SkillContentTest`、`AssistantWiringTest`、`TradingSchedulerTest`），另有评测/冒烟辅助类 |
| `core/src/test/resources/golden/` | 7 个场景金标准 + `tools/`（99 个工具黄金）+ `rows/`（102 个数据库行黄金） |
| `core/src/test/resources/fixtures/` | `stock-snapshot.db`（冻结行情/财报库）、`research-memory.db`（旧档案样本） |
| `core/src/test/resources/skills-python/` | 14 个快照：13 个 Python 原文快照 + `stock_screening.md`（跟踪 Java skill，含 Java 独有的 `screen_stocks` 用法；`business_model` 无快照），用于 skill 正文逐字比对 |
| `data/src/test/resources/wiremock/eastmoney` | 82 个映射（含 56 页股票列表） |
| `data/src/test/resources/wiremock/market` | 21 个映射（新浪/腾讯/同花顺/财联社/乐咕/东财/央视） |
| `data/src/test/resources/wiremock/sina` | 15 个映射（5 家公司 × 三张报表） |
| `app/src/test/resources/test-web/` | 占位静态页，用于安全与静态资源断言 |

## 6. 其他

- `frontend/app.js`（1845 行）：令牌输入、markdown + 引用渲染、会话/聊天/运行详情/档案页逻辑、日 K 面板（`KlineChart`，SVG + MA5/10/20 + 悬停十字线 + 拖动平移/滚轮缩放，默认取 500 根、显示最近 120 根）。
- `frontend/index.html`（640 行）：页面结构，含 `<chat-pane>` 模板与可拖宽的日 K 侧栏。
- `frontend/boot.js`（185 行）：启动动画，Esc/空格跳过，12s 兜底。
- `frontend/styles.css`（1588 行）。
- `frontend/assets/`：本地内置 Vue 3.5.44、marked 18.1.1、DOMPurify 3.4.17、启动视频 `boot/1.mp4`。
- `frontend/README.md`：**已过时**（仍写 Streamlit 8502 / `data/run_logs/`），以本目录的文档为准。

## 7. 本机运行产物（`var/`，不提交）

| 路径 | 内容 |
| --- | --- |
| `var/app.db` | SQLite（44 张业务表 + `flyway_schema_history`/`sqlite_sequence`，共 46 张） |
| `var/runs/<run_id>.json` | 运行原文，`run_id` 形如 `20261031T111246-0da539f0`，保留最新 200 份 |
| `var/sessions/default/**` | AgentScope 会话状态 |
| `var/workspace/` | HarnessAgent 工作区 |
| `var/logs/audit.log` | `/api/**` 请求审计日志（JSON Lines），按 10MB/天滚动，保留 30 天 |

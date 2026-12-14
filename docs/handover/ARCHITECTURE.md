# 架构

## 1. 分层与依赖方向

Maven 三模块，端口—适配器（hexagonal）风格：

```mermaid
graph TD
    subgraph app["app（Spring Boot 入口）"]
        A1["api: AskController / ConversationController / ResearchController / HealthController / SseWriter"]
        A2["security: SecurityConfig / TokenAuthFilter / ApiTokenProperties"]
        A3["config: AssistantConfig / MemoryImportRunner"]
    end
    subgraph core["core（领域与编排，无框架 Web/DB 依赖）"]
        C1["service: AskService / QuestionRouter / ContextMeter / CompanyResolver"]
        C2["agent: AgentEngine / AgentFactory / ToolCallCache / StreamListener"]
        C3["tool: ToolRegistry / 38 个 ResearchTool / ToolSchemas"]
        C4["port: 34 个端口接口"]
        C5["domain / citation / run / research / valuation"]
    end
    subgraph data["data（上游与持久化实现）"]
        D1["adapter/eastmoney · f10 · finance · market · memory"]
        D2["persistence: MyBatis-Plus Mapper/Entity、会话仓库、缓存库"]
        D3["upstream: RestClientUpstreamClient"]
        D4["sync: StockMasterSync / ScreenDataSync"]
        D5["db/migration/sqlite: Flyway V1–V14"]
    end
    A1 --> C1
    A1 --> C2
    A3 --> C3
    A3 --> C2
    D1 --> C4
    D2 --> C4
    D1 --> D3
    D2 --> D5
    C1 --> C4
    C2 --> C3
    C3 --> C4
```

依赖规则（`app/.../ModuleBoundaryTest`，ArchUnit 强制）：

1. `core` 不依赖 `data`、`app`。
2. `data` 不依赖 `app`。
3. `core` 不出现 Web、MyBatis、JDBC 类型。
4. `io.agentscope..` 只允许出现在 `core.agent`。

装配点只有 `app/config/AssistantConfig`：它把 `data` 的适配器注入 `core` 的工具/服务。`core` 里所有外部能力都走 `core.port`。

## 2. 模块依赖图（类级别，主要节点）

```mermaid
graph LR
    AskC[AskController] --> AskS[AskService]
    AskS --> Router[QuestionRouter]
    AskS --> Meter[ContextMeter]
    AskS --> Store[ConversationRepository]
    AskS --> RunStore[RunStore]
    AskS --> Engine[AgentEngine]
    Engine --> Reg[ToolRegistry]
    Engine --> Cache[ToolCallCache]
    Engine --> Rec[RunRecorder]
    Engine --> Cit[CitationValidator]
    Engine --> StateStore[JsonFileAgentStateStore]
    Reg --> T1["CompanyTool 子类（20 个）"]
    Reg --> T2["Market/News/Sector/Screen/Strategy/Review 工具"]
    Reg --> T3["Memory 工具（5 个）"]
    T1 --> Ports["core.port.*Port"]
    T2 --> Ports
    T3 --> MemPort[ResearchMemoryPort]
    Ports -.实现.-> Adapters["data.adapter.*（20+ 适配器）"]
    MemPort -.实现.-> MemStore[ResearchMemoryStore]
    Adapters --> Upstream[RestClientUpstreamClient]
    Adapters --> CacheStore[ResearchCacheStore / 各表 Mapper]
    Store -.实现.-> ConvRepo[ConversationRepositoryImpl]
```

## 3. 启动装配

`Application.main` 先创建 `${APP_DATA_DIR:./var}`，再启动 Spring。

| Bean | 位置 | 作用 |
| --- | --- | --- |
| `askExecutor` | `app.api.ApiConfig` | `newVirtualThreadPerTaskExecutor()`，SSE 工作线程 |
| `toolSchemas` | `AssistantConfig` | `ToolSchemas.loadDefault()` 读 `/tool-schemas.json` |
| `companyResolver` | `AssistantConfig` | 包 `CompanyDirectory`（data 的 `StockDirectoryAdapter`） |
| `toolRegistry` | `AssistantConfig` | Python 32 个保持相对顺序；Java 新增的 `screen_stocks` 插在 `screen_candidates` 之后，`web_search` 追加末尾（聊天共 34 个） |
| `agentProperties` | `AssistantConfig` | 读 `APP_SKILLS_DIR` / `APP_DATA_DIR`；默认模型 `deepseek:deepseek-v4-flash`、`maxTurns=10` |
| `runStore` | `AssistantConfig` | `FileRunStore(dataDir/runs)`，保留 200 份 |
| `questionRouter` / `contextMeter` | `AssistantConfig` | 路由与占用估算 |
| `assistantEngine` | `AssistantConfig` | 有 `DEEPSEEK_API_KEY` → `AgentFactory.create(...)`；否则 `UnavailableEngine` |
| `askService` | `AssistantConfig` | 编排 |
| `securityFilterChain` | `app.security.SecurityConfig` | 令牌过滤、无状态、公开路径 |
| `upstreamClient` | `data.config.UpstreamConfig` | `RestClientUpstreamClient` |
| Mapper 扫描 | `data.config.MybatisPlusConfig` | `@MapperScan("com.investmentresearch.data.persistence")` |
| `MemoryImportRunner` | `app.config` | `ApplicationRunner`，按 `APP_MEMORY_IMPORT` 导入旧档案 |
| `StockMasterSync.refresh` | `data.sync` | `@Scheduled(cron="0 0 6 * * *")` 每日 06:00 刷新股票主表 |
| `ScreenDataSync.daily` / `catchUp` | `data.sync` | `@Scheduled(cron="0 30 15 * * MON-FRI", zone="Asia/Shanghai")` 同步筛选行情 + 财务快照；启动时快照为空或落后 >3 天补跑；`app.screen.sync-enabled` 控制 |
| `tradingContext` / `tradingToolRegistry` / `tradingEngine` | `TradingConfig` | 交易 Agent 的提示词上下文、聊天 34 个工具 + 4 个交易工具、独立引擎（同为 `UnavailableEngine` 回落） |
| `tradingService` / `tradingExecutor` / `tradingScheduler` | `TradingConfig` | 阶段编排、盘中按计划成交、定时与补跑 |
| `tradingDayGate` / `quoteCache` / `tradingView` / `tradingBroadcaster` / `tradingExperience` | `TradingConfig` | 交易日门禁、盘中报价缓存、只读页面视图、交易 SSE、Agent 维护的长期经验文档（`var/trading/experience.md`） |

## 4. 核心业务调用序列（一次提问）

```mermaid
sequenceDiagram
    autonumber
    participant B as 浏览器 (frontend/app.js)
    participant F as TokenAuthFilter
    participant AC as AskController
    participant AS as AskService
    participant QR as QuestionRouter
    participant CR as ConversationRepository
    participant AE as AgentEngine
    participant HA as HarnessAgent
    participant CT as CachedTool
    participant TR as ToolRegistry
    participant AD as data 适配器
    participant UP as 上游 HTTP
    participant DB as SQLite
    participant RS as FileRunStore
    participant SW as SseWriter

    B->>F: POST /api/ask (Bearer)
    F->>AC: 放行
    AC->>AC: 校验 question 非空
    AC->>SW: 创建 SseEmitter（10 分钟）
    AC->>AS: ask(conversationId, question, sink)（虚拟线程）
    AS->>CR: find(conversationId)
    AS->>QR: route(currentCode, currentName, question)
    QR-->>AS: Route(code, name, reset)
    alt 未识别，且不是概念问题
        AS->>SW: warning 事件
    else 公司 / 大盘 / 通用问答
        AS->>CR: create(...)（必要时）
        AS->>SW: state 事件
        AS->>CR: append(user message)
        AS->>AE: ask(cid, code, name, question, listener)
        AE->>AE: RunRecorder.start
        AE->>HA: streamEvents(userMsg, RuntimeContext)
        HA->>CT: 调用工具
        CT->>TR: run(name, args, defaultCompany)
        TR->>AD: 端口方法
        AD->>UP: GET（60s 超时、2 次尝试、并发 4）
        AD->>DB: 读缓存 / 写回
        AD-->>TR: ToolResult
        TR-->>CT: ToolResult
        CT->>AE: ToolResultBlock(SUCCESS)
        AE->>SW: tool 事件 + meter
        HA-->>AE: AGENT_RESULT
        AE->>AE: CitationValidator.validate(text, registry)
        AE-->>AS: AskResult(text, sources, trace, issues, run, raw)
        AS->>RS: write(run payload) → {id, file_bytes}
        AS->>CR: append(assistant message + raw)
        AS->>CR: updateUsage
        AS->>SW: done 事件
    end
    SW-->>B: data: {...} × N，连接结束
```

### 4.1 后台交易 Agent（阶段 + 盘中轮询）

```mermaid
sequenceDiagram
    autonumber
    participant SC as TradingScheduler
    participant G as TradingDayGate
    participant TS as TradingService
    participant AE as tradingEngine
    participant TE as TradingExecutor
    participant QP as QuotePort
    participant R as TradingRepository
    participant BR as TradingBroadcaster

    SC->>G: status(today)（行情日期 == today 才算交易日）
    alt 非交易日 / 未确认
        G-->>SC: HOLIDAY / UNCONFIRMED
    else TRADING
        SC->>TS: runPhase(date, PRE_MARKET, listener)
        TS->>AE: ask(上下文 + 阶段要求)
        AE-->>TS: 调用工具（含 save_trade_plan / save_trading_journal）
        TS->>R: 阶段记录、计划、复盘、run 记录
        TS-->>SC: PhaseRecord
        SC->>BR: phase started / finished
        loop 连续竞价，每 poll-seconds
            SC->>TE: tick(date, now)
            TE->>QP: quotes(计划内代码，不缓存)
            TE->>R: 触发则 claim 计划项 → 账户/持仓/成交（PERSIST_INTERVAL_MS=60s 落 tick）
            TE-->>SC: TickResult
            SC->>BR: monitor 事件
        end
    end
```

阶段串行：单线程 daemon executor + `AtomicBoolean`，午盘/收盘不复跑，盘前失败在 09:45 重试一次。
阶段超时 `app.trading.phase-timeout-minutes`（默认 15）会把阶段写成 `ERROR` 并保留已有元数据。

## 5. 关键数据流

### 5.1 工具结果 → 引用 → 回答

```mermaid
flowchart LR
    U["上游 JSON/HTML"] --> P["适配器解析"]
    P --> R["ToolResult{ok,company,as_of,sources,data}"]
    R --> C["ToolCallCache（同参数复用）"]
    R --> S["RunState.sources + TraceStep + raw；会话级 sources.json"]
    S --> RR["RunRecorder.toolStage → run JSON"]
    S --> SSE["SSE tool 事件"]
    R --> M["模型消息（toMessageJson）"]
    M --> T["模型回答含 [[source-id]]"]
    T --> V["CitationValidator：未知 id → [?] + issues"]
    V --> MSG["message 表（含 raw）"]
    V --> DONE["SSE done 事件"]
    MSG --> EV["GET /evidence?source_id=（回取 raw）"]
    RR --> RUN["GET /runs/{runId}（时间线）"]
```

### 5.2 上下文占用

`ContextMeter.usage` = `FIXED_TOKENS`（system.md + tool-schemas.json 的固定成本）+ 消息文本估算 + 每消息 4 tokens 开销 ×（消息数+2）+ 当前草稿估算。预算 `BUDGET_TOKENS=55_000`，硬上限 `HARD_TOKENS=80_000`（只上报，实际由 harness `triggerTokens(properties.compactionTokens())` 触发压缩；聊天默认 55_000，交易引擎 120_000）。SSE 的 `meter` 事件按 ≥400ms 节流。

### 5.3 会话切换

- 问题里出现公司（全名、别名、代码一起看；重叠取更长；名称压过另一家的裸代码；二字要有边界）→ `Route.code` 为该公司；与当前会话 `primaryCode` 不同则 `reset=true`，开新会话并提示「已切换到 …」。
- 问题是大盘（强词，或「市场/新闻/政策/策略/情绪/走势」再加时间、怎么样、有什么）且没有点名公司 → `Route.code="MARKET"`。概念问法（什么是市盈率、什么是市场风险）不算大盘。当前公司会话里用「它/该股」指代则留下该公司。
- 没有公司也没有当前会话、但是概念问法 → `Route.code="GENERAL"`（名称「问答」），进模型，不绑默认公司。
- 都没有 → 保留当前会话；无当前会话 → warning，不建会话。

### 5.4 参数化筛选快照

```mermaid
flowchart LR
    EM["东财 clist（行情，约 56 页）"] --> MS["ScreenMarketSource"]
    EF["东财 RPT_LICO_FN_CPD（业绩报表，约 7 期）"] --> FS["ScreenFinanceSource"]
    MS --> SY["ScreenDataSync（15:30 + 启动补跑）"]
    FS --> SY
    SY -->|"事务内整表替换 / upsert"| SQ[("screen_quote / screen_finance")]
    SQ --> AD["ScreenSnapshotAdapter"]
    AD --> SC["StockScreen（过滤/排序/截断）"]
    SC --> TOOL["ScreenStocksTool → 聊天/交易 Agent"]
```

同步失败保留上一份快照；工具查询只读两张表，`as_of` 取行情 `trade_date`。`filters` 为空时 `ScreenStocksTool` 透传 `screen_candidates` 的结果并标 `mode=quant`。

## 6. 数据抓取、处理、存储分别在哪

| 环节 | 位置 |
| --- | --- |
| 抓取 | `data/adapter/**`，统一走 `data/upstream/RestClientUpstreamClient`（RestClient + JDK HttpClient，禁代理、Mozilla UA、60s、最多 2 次、全局并发 4） |
| 解析/清洗 | 各适配器内部；共享工具类 `EastmoneySupport`、`DatacenterSupport`、`ValuationSupport`（eastmoney）、`F10Support`、`FinanceSupport`、`MarketSupport`，测试侧还有 `EastmoneyTestSupport`/`F10TestSupport` |
| 纯计算 | `core/research/**`（市场分类、新闻、板块、筛选、策略、复盘）与 `core/valuation` |
| 持久化 | `data/persistence/**`：MyBatis-Plus Mapper 做 CRUD，JdbcTemplate/TransactionTemplate 做 upsert、动态 SQL、多语句事务 |
| 进程内缓存 | 各适配器的 `ConcurrentHashMap` 短 TTL；`ToolCallCache` 按会话缓存工具结果（18 个时效性工具除外），有容量与 30 分钟 TTL 上限 |
| 文件 | `var/runs/*.json`（运行原文）、`var/sessions/**`（AgentScope 状态）、`var/workspace/`（harness 工作区） |
| 数据库 | `var/app.db`（Flyway V1–V14） |

## 7. 架构问题与技术债（代码可见）

| 问题 | 证据 | 影响 |
| --- | --- | --- |
| `AgentEngine` 是 694 行的上帝类：装配、事件映射、缓存、引用、运行记录、中间件全在一起 | `core/agent/AgentEngine.java` | 改一处事件映射要读全文件；单测靠 `ScriptedModel` 兜 |
| 工具层重复小工具方法：`CompanyTool` 与 `ResolveCompanyTool` 各有一套 int/text 解析；两个 memory 工具各有一份 map 强转 | `CompanyTool.java:132-156`、`ResolveCompanyTool.java:72-94`、`AppendResearchRecordTool.java:60`、`UpdateResearchRecordTool.java:40` | 改参数语义要改两处 |
| `AgentEngine` 的 `TOOL_RESULT_END` 分支有两段几乎相同的 trace/stage/事件代码 | `AgentEngine.java:284-339` | 容易只改一段 |
| `ContextMeter` 为了校验完整解析一遍 `tool-schemas.json` 再丢弃 | `ContextMeter.java:61` | 启动多一次 JSON 解析，无害 |
| `ToolCallCache` 曾无容量/TTL 上限（已修：每会话 200 条 / 500 会话 / 30 分钟 TTL，LRU 淘汰） | `ToolCallCache.java` | 长会话内存增长已受控；500 个会话同时活跃时才会驱逐未删的旧会话 |
| `FileRunStore.prune` 把目录里所有 `*.json` 都当运行文件 | `FileRunStore.java:100` | 目录里放别的 JSON 会被误删 |
| ~~路由用宽泛子串匹配大盘词（“市场”“新闻”“政策”…）~~ 已收紧：这六个词要搭配时间或问法，概念问法走 `GENERAL` | `QuestionRouter` | — |
| `ConversationController` 每个请求多次 `find`/`messages` 扫描，无事务 | `ConversationController.java:100,116,133,189,245` | 会话消息多时重复查询 |
| 静态资源白名单与前端文件列表硬编码耦合 | `SecurityConfig.java:20-33` | 新增文件容易 401 |
| `data` 模块 17.7k 行、20+ 适配器，缺一层统一的「按域取数」抽象 | `data/adapter/**` | 各适配器各自实现缓存/新鲜度/分页 |
| 没有 CI 配置；质量门禁靠本地 `mvn verify` + spotless | 仓库无 `.github/` | 回归依赖人工 |

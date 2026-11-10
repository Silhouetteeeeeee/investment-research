# 全市场参数化筛选 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 新增 `screen_stocks` 工具：模型按问题传 `filters`/`sort`/`limit`，后端在落库的全市场行情 + 财务数据上过滤排序；不传条件时退回现有量化筛选。

**Architecture:** core 放纯筛选逻辑与端口；data 每天 15:30 抓东财行情快照与业绩报表，整表替换 `screen_quote`、增量写 `screen_finance`（V14）；工具只读数据库。聊天注册后交易 registry 自动继承。

**Tech Stack:** Java 21、Spring Boot 3.5.16、MyBatis-Plus/JdbcTemplate、SQLite + Flyway、WireMock、AgentScope `HarnessAgent`。

**Spec:** `docs/superpowers/specs/2026-11-09-parameterized-screening-design.md`

## Global Constraints

- 密钥只从环境变量读；不写进代码、日志、测试、文档。
- Python 仓库 `D:\Programming\PythonProject` 只读。
- 架构边界：`core` 不依赖 `data`/`app`，不出现 Web/MyBatis/JDBC 类型；`io.agentscope..` 只出现在 `core.agent`。
- 新增迁移只能是 `V14__screen_snapshot.sql`；不改 V1–V13。
- `screen_stocks` 是 Java 新增，schema 手写追加到 `tool-schemas.json`，`ToolSchemasTest` 注明。
- 每个任务 TDD：先写失败测试并确认失败原因，再实现；提交信息 `feat(screening): …` / `fix(screening): …`。
- 每任务结束跑对应模块测试；最终 `env DEEPSEEK_API_KEY= ./mvnw verify` 与 `./mvnw -q spotless:check` 双绿。
- 不 push、不合并；分支 `feat/trading-agent`。
- 构建命令用 `-pl <mod> -am`；本机 `JAVA_HOME=/c/Users/dudu/.jdks/ms-21.0.10`。

## Review Focus

- 上游把数值返回成 `"-"` 或 null（停牌、银行无毛利率）：解析不能抛异常，该指标按缺失处理。
- 行情分页中途失败或总数变化：不得写入半张表。
- 节假日/停牌行的 `f124` 是旧日期：`trade_date` 取最大值，不能把休市日标成交易日。
- `filters`/`sort` 传入未知字段、错误类型或超过条数：明确失败并列出合法值，不静默忽略。
- 财务报告期缺失（新股、尚未披露）：指标为 null，判为不满足，不能当 0。

---

### Task 1: core 筛选模型与纯逻辑

**Files:**
- Create: `core/src/main/java/com/investmentresearch/core/domain/screen/ScreenFilter.java`
- Create: `core/src/main/java/com/investmentresearch/core/domain/screen/ScreenSort.java`
- Create: `core/src/main/java/com/investmentresearch/core/domain/screen/StockScreenQuery.java`
- Create: `core/src/main/java/com/investmentresearch/core/domain/screen/ScreenQuote.java`
- Create: `core/src/main/java/com/investmentresearch/core/domain/screen/ScreenFinance.java`
- Create: `core/src/main/java/com/investmentresearch/core/port/StockScreenPort.java`
- Create: `core/src/main/java/com/investmentresearch/core/research/StockScreen.java`
- Test: `core/src/test/java/com/investmentresearch/core/research/StockScreenTest.java`

**Interfaces:**
- Consumes: 无。
- Produces:
  - `record ScreenFilter(String field, String op, Object value)`
  - `record ScreenSort(String field, String order)`
  - `record StockScreenQuery(List<ScreenFilter> filters, List<ScreenSort> sort, int limit)`
  - `record ScreenQuote(String code, String name, String industry, Double price, Double chgPct, Double amountYi, Double turnover, Double pe, Double pb, Double totalCapYi, String tradeDate)`
  - `record ScreenFinance(String code, String reportDate, Double eps, Double revenue, Double netProfit, Double roe, Double grossMargin, Double revenueYoy, Double profitYoy, Double ocfPerShare, String updateDate)`
  - `interface StockScreenPort { ToolResult screen(StockScreenQuery query); }`
  - `StockScreen.screen(StockScreenQuery query, List<ScreenQuote> quotes, List<ScreenFinance> finances, String asOf, String fetchedAt, LocalDate today) -> ToolResult`
  - `StockScreen.boardOf(String code) -> String`

- [ ] **Step 1: 写失败测试**

在 `StockScreenTest` 里覆盖：

```java
@Test void filters_are_and_and_missing_metric_fails()
// pe=10/roe=15 通过；pe=10/roe=null 不通过

@Test void boards_in_matches_six_digit_codes()
// new ScreenFilter("boards", "in", List.of("创业板")) 只留 300/301

@Test void multi_sort_puts_null_last_and_ties_fall_back_to_code()
// 先 roe desc 再 pe asc；roe 为 null 的排最后；全等按 code 升序

@Test void derived_metrics_are_computed_from_finance()
// ps = totalCapYi*1e8/revenue；net_margin；ocf_to_profit

@Test void ocf_positive_years_counts_known_annual_reports()
// 3 个年报 2 正 1 负 → 2；只有 2 个年报且条件 >=3 → 不满足

@Test void invalid_field_lists_allowed_values()
// assertThat(result.error()).contains("unknown").contains("roe")

@Test void finance_needed_but_empty_fails()
// filter roe + finances 空 → error contains "财务数据尚未同步"

@Test void stale_quote_data_adds_note()
// today - asOf > 3 天 → notes 含「行情为 2025-01-01 收盘数据」
```

- [ ] **Step 2: 跑测试确认失败**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl core -am test -Dtest=StockScreenTest`
Expected: 编译失败 / 类不存在。

- [ ] **Step 3: 实现记录与端口**

按上面的签名创建 5 个 record 和 `StockScreenPort`。数值一律 `Double`，缺失就是 `null`。

- [ ] **Step 4: 实现 `StockScreen`**

要点：

- 合法字段：
  - 行情：`pe,pb,market_cap,price,chg_pct,turnover,amount`
  - 财务：`ps,roe,gross_margin,net_margin,revenue_growth,profit_growth,ocf_per_share,ocf_to_profit,ocf_positive_years`
  - 分类：`boards`（只允许 `in`，值为字符串或字符串列表）
- 数值字段 op 只允许 `> >= < <= =`；否则失败并列出合法 op。
- `filters` 最多 10 条、`sort` 最多 3 条；`limit` 钳到 1..50。
- `boardOf`：`600/601/603/605`→沪市主板，`000/001/002/003`→深市主板，`300/301`→创业板，`688/689`→科创板，其余「其他」。
- 每只股票取 `reportDate` 最大的财务行；`ps` 用最近年报 `reportDate` 以 `-12-31` 结尾的 `revenue`。
- `ocf_positive_years`：该股票以 `-12-31` 结尾的报告按日期倒序取 3 条，数 `ocfPerShare > 0`；若条件值 > 已知年度数，判为不满足。
- 过滤：缺值（null）一律不满足；不把 0 当缺失。
- 排序：逐字段比较，null 永远排最后；全部相等按 `code` 升序。
- 输出候选字段：`code,name,board,industry,price,market_cap,pe,pb,ps,roe,gross_margin,net_margin,revenue_growth,profit_growth,ocf_per_share,ocf_to_profit,ocf_positive_years,report_date`，比率保留 2 位小数。
- `universe`：`scanned` = 行情行数；`excluded` 统计 `ST/退市`、`无报价`；`after_filters`。
- `notes` 固定两条：「缺少的指标按不满足处理」「ROE 与增速为报告期累计值」；`asOf` 早于 `today.minusDays(3)` 再加一条。
- 来源：每只候选 `quote:<code>:<trade_date>`；有财务行再加 `finance:<code>:<report_date>`；`fetchedAt` 用参数值。
- 需要财务字段但 `finances` 为空 → `ToolResult.failure(null, "筛选失败：财务数据尚未同步")`。
- 无候选 → 成功，空 `candidates`。

- [ ] **Step 5: 跑测试确认通过**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl core -am test -Dtest=StockScreenTest`
Expected: PASS。

- [ ] **Step 6: 提交**

```bash
git add core/src/main/java/com/investmentresearch/core/domain/screen core/src/main/java/com/investmentresearch/core/port/StockScreenPort.java core/src/main/java/com/investmentresearch/core/research/StockScreen.java core/src/test/java/com/investmentresearch/core/research/StockScreenTest.java
git commit -m "feat(screening): 参数化筛选的核心逻辑与端口"
```

---

### Task 2: `screen_stocks` 工具、schema 与注册

**Files:**
- Create: `core/src/main/java/com/investmentresearch/core/tool/ScreenStocksTool.java`
- Modify: `core/src/main/resources/tool-schemas.json`（末尾追加第 39 条）
- Modify: `core/src/test/java/com/investmentresearch/core/tool/ToolSchemasTest.java`
- Test: `core/src/test/java/com/investmentresearch/core/tool/ScreenStocksToolTest.java`

注册（`AssistantConfig` + 两个 wiring 测试）放在 Task 6：`AssistantWiringTest` 是完整 `@SpringBootTest`，而 `StockScreenPort` 的唯一 Bean 由 Task 6 提供；在 Task 2 提前注册会让上下文启动失败。

**Interfaces:**
- Consumes: `ScreenPort.screen(int,double)`、`StockScreenPort.screen(StockScreenQuery)`、`ToolSchemas.get("screen_stocks")`。
- Produces: `new ScreenStocksTool(ScreenPort quant, StockScreenPort screen, ToolSchemas schemas)`。

- [ ] **Step 1: 写失败测试**

```java
@Test void empty_filters_delegates_to_quant_and_marks_mode()
// quant.screen(20,1.0) 被调用；返回 data 含 mode=quant

@Test void filters_are_parsed_into_query_and_limit_clamped()
// limit 99 -> 50；filters 原样传入 port

@Test void malformed_filter_payload_fails()
// filters=[{"field":"pe"}] -> error 含 "filters"

@Test void schema_is_registered()
// schemas.get("screen_stocks") 存在且 parameters 有 properties
```

- [ ] **Step 2: 跑测试确认失败**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl core -am test -Dtest=ScreenStocksToolTest`
Expected: 编译失败（类不存在）。

- [ ] **Step 3: 实现工具**

```java
public final class ScreenStocksTool implements ResearchTool {
    public ScreenStocksTool(ScreenPort quant, StockScreenPort screen, ToolSchemas schemas) { ... }

    @Override public ToolResult execute(Map<String, Object> arguments, String defaultCompany) {
        // filters 缺失/空 -> quant.screen(clamp(limit,3,30), 1.0)，data 复制后 put("mode","quant")
        // 否则解析 filters/sort，limit 默认 20 钳到 1..50，调 screen.screen(query)
    }
}
```

解析规则：`filters` 必须是数组，元素必须是对象且有 `field`、`op`；`sort` 同理，`order` 缺省 `desc`；结构不对返回 `ToolResult.failure(null, "筛选失败：filters 格式错误")`。

- [ ] **Step 4: 手写 schema**

在 `tool-schemas.json` 末尾按现有格式追加 `"screen_stocks"`：description 写清「只传与问题相关的条件；不传 filters 时退回量化筛选；ROE/增速为报告期累计；负 PE/PB 视为缺失；行情为上一交易日收盘」，`filters`（maxItems 10）、`sort`（maxItems 3）、`limit`（1..50，default 20），`additionalProperties: false`。

- [ ] **Step 5: 计数**

`ToolSchemasTest` 断言改为 39。注册与 wiring 计数在 Task 6 做（见 Files 说明）。

- [ ] **Step 6: 跑测试**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl core -am test -Dtest=ScreenStocksToolTest,ToolSchemasTest`
Expected: 全部 PASS。

- [ ] **Step 7: 提交**

```bash
git add core/src/main/java/com/investmentresearch/core/tool/ScreenStocksTool.java core/src/main/resources/tool-schemas.json core/src/test/java/com/investmentresearch/core/tool/ScreenStocksToolTest.java core/src/test/java/com/investmentresearch/core/tool/ToolSchemasTest.java
git commit -m "feat(screening): screen_stocks 工具与 schema"
```

---

### Task 3: V14 迁移与 `ScreenSnapshotStore`

**Files:**
- Create: `data/src/main/resources/db/migration/sqlite/V14__screen_snapshot.sql`
- Create: `data/src/main/java/com/investmentresearch/data/persistence/ScreenSnapshotStore.java`
- Test: `data/src/test/java/com/investmentresearch/data/persistence/ScreenSnapshotStoreTest.java`

**Interfaces:**
- Consumes: `ScreenQuote`、`ScreenFinance`。
- Produces:
  - `void replaceQuotes(List<ScreenQuote> rows, String fetchedAt)`
  - `void upsertFinance(List<ScreenFinance> rows, String fetchedAt)`
  - `List<ScreenQuote> loadQuotes()`
  - `List<ScreenFinance> loadFinance()`
  - `String latestTradeDate()`（无数据返回 null）
  - `String latestFetchedAt()`

- [ ] **Step 1: 写失败测试**

用 `DailyReportStoreTest` 的 Flyway + `DriverManagerDataSource` 模式：

```java
@Test void replacing_quotes_drops_rows_not_in_the_new_snapshot()
@Test void finance_upsert_is_keyed_by_code_and_report_date()
@Test void latest_trade_date_returns_max_and_null_when_empty()
```

- [ ] **Step 2: 跑测试确认失败**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl data -am test -Dtest=ScreenSnapshotStoreTest`
Expected: 表不存在 / 类不存在。

- [ ] **Step 3: 写迁移**

```sql
CREATE TABLE IF NOT EXISTS screen_quote (
    code TEXT PRIMARY KEY, name TEXT NOT NULL, industry TEXT,
    price REAL, chg_pct REAL, amount_yi REAL, turnover REAL,
    pe REAL, pb REAL, total_cap_yi REAL,
    trade_date TEXT NOT NULL, fetched_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS screen_finance (
    code TEXT NOT NULL, report_date TEXT NOT NULL,
    eps REAL, revenue REAL, net_profit REAL, roe REAL, gross_margin REAL,
    revenue_yoy REAL, profit_yoy REAL, ocf_per_share REAL,
    update_date TEXT, fetched_at TEXT NOT NULL,
    PRIMARY KEY (code, report_date)
);
CREATE INDEX IF NOT EXISTS idx_screen_finance_report ON screen_finance(report_date);
```

- [ ] **Step 4: 实现 store**

用 `JdbcTemplate`：`replaceQuotes` 先 `delete from screen_quote` 再批量 insert；`upsertFinance` 用 `on conflict(code, report_date) do update`。`loadQuotes/loadFinance` 返回 record 列表。加 `@Component` 与公开 `@Autowired (JdbcTemplate)` 构造（Task 6 的 Bean 注入依赖它；`fetchedAt` 由调用方传入，store 不需要 Clock）。`latestFetchedAt()` 取 `screen_quote` 的 `max(fetched_at)`，为空时回落到 `screen_finance`，两者都空返回 null。

- [ ] **Step 5: 跑测试**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl data -am test -Dtest=ScreenSnapshotStoreTest`
Expected: PASS。

- [ ] **Step 6: 提交**

```bash
git add data/src/main/resources/db/migration/sqlite/V14__screen_snapshot.sql data/src/main/java/com/investmentresearch/data/persistence/ScreenSnapshotStore.java data/src/test/java/com/investmentresearch/data/persistence/ScreenSnapshotStoreTest.java
git commit -m "feat(screening): V14 筛选快照表与存储"
```

---

### Task 4: 行情快照抓取 `ScreenMarketSource`

**Files:**
- Create: `data/src/main/java/com/investmentresearch/data/adapter/eastmoney/ScreenMarketSource.java`
- Test: `data/src/test/java/com/investmentresearch/data/adapter/eastmoney/ScreenMarketSourceTest.java`

**Interfaces:**
- Consumes: `UpstreamClient.get(url, Map.of())`、`ScreenQuote`。
- Produces: `List<ScreenQuote> fetchAll()`；构造函数 `(UpstreamClient client, String endpoint, Clock clock)`。

- [ ] **Step 1: 写失败测试（WireMock，内联 stub）**

```java
@Test void pages_until_total_is_reached_and_skips_empty_pages()
@Test void parses_amounts_caps_and_trade_date_from_f124()
// f6=1_000_000_000 -> amountYi=10.0；f20=50_000_000_000 -> totalCapYi=500.0
// f124=1794211920 -> trade_date=2026-11-09（Asia/Shanghai）

@Test void dash_values_become_null_and_row_is_kept()
// f2="-",f9="-" -> price/pe 为 null，行仍返回

@Test void broken_page_throws_instead_of_returning_partial_list()
```

- [ ] **Step 2: 跑测试确认失败**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl data -am test -Dtest=ScreenMarketSourceTest`
Expected: 类不存在。

- [ ] **Step 3: 实现**

- URL 参数与 `StockMasterSync` 一致：`pn/pz=100/po=1/np=1/fltt=2/invt=2/fid=f12`，`fs` 用 `m:0+t:6,m:0+t:80,m:1+t:2,m:1+t:23`，`fields=f2,f3,f6,f8,f9,f12,f14,f20,f23,f100,f124`。
- 首页读 `data.total` 推页数；累计条数达到 `total` 才算成功，到达之前出现空页/短页、或分页中途 `data.total` 变化，都抛 `UpstreamException`（整表替换不能写入半张表）；任一页结构异常同样抛出；缺 `f12` 的行跳过。
- 数值字段 `"-"`/缺失 → null；`amountYi=f6/1e8`，`totalCapYi=f20/1e8`。
- `f124` 秒级时间戳 → `Instant.ofEpochSecond(...).atZone(ZoneId.of("Asia/Shanghai")).toLocalDate().toString()`；缺失时用 `LocalDate.now(clock)` 并记 WARN（spec 的降级口径）。
- 端点可注入：`@Value("${app.screen.quote-url:https://push2.eastmoney.com/api/qt/clist/get}")`；类加 `@Component`，照 `ScreenAdapter` 的双构造：`@Autowired (client, endpoint)` 委托给包内可见的 `(client, endpoint, clock)`，生产 clock 固定 `Clock.system(ZoneId.of("Asia/Shanghai"))`（Task 7 注入依赖它）。

- [ ] **Step 4: 跑测试**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl data -am test -Dtest=ScreenMarketSourceTest`
Expected: PASS。

- [ ] **Step 5: 提交**

```bash
git add data/src/main/java/com/investmentresearch/data/adapter/eastmoney/ScreenMarketSource.java data/src/test/java/com/investmentresearch/data/adapter/eastmoney/ScreenMarketSourceTest.java
git commit -m "feat(screening): 全市场行情快照抓取"
```

---

### Task 5: 财务报表抓取 `ScreenFinanceSource`

**Files:**
- Create: `data/src/main/java/com/investmentresearch/data/adapter/eastmoney/ScreenFinanceSource.java`
- Test: `data/src/test/java/com/investmentresearch/data/adapter/eastmoney/ScreenFinanceSourceTest.java`

**Interfaces:**
- Consumes: `UpstreamClient`、`ScreenFinance`。
- Produces:
  - `List<ScreenFinance> fetch(String reportDate)`（单期全量，异常抛 `UpstreamException`）
  - `static List<String> reportPeriods(LocalDate today)`
  - 构造函数 `(UpstreamClient client, String endpoint)`

- [ ] **Step 1: 写失败测试**

```java
@Test void report_periods_at_2026_11_09_are_4_quarters_plus_4_annuals_deduped()
// [2026-09-30,2026-06-30,2026-03-31,2025-12-31,2024-12-31,2023-12-31,2022-12-31]

@Test void fetch_pages_result_and_keeps_only_a_share_rows()
@Test void duplicate_code_keeps_latest_update_date()
@Test void null_and_text_values_are_parsed_like_the_spec()
// WEIGHTAVG_ROE=8.07, MGJYXJJE=14.59, XSMLL=null
```

- [ ] **Step 2: 跑测试确认失败**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl data -am test -Dtest=ScreenFinanceSourceTest`
Expected: 类不存在。

- [ ] **Step 3: 实现**

- URL：`endpoint + "?reportName=RPT_LICO_FN_CPD&columns=SECURITY_CODE,SECURITY_TYPE,REPORTDATE,BASIC_EPS,TOTAL_OPERATE_INCOME,PARENT_NETPROFIT,WEIGHTAVG_ROE,YSTZ,SJLTZ,MGJYXJJE,XSMLL,UPDATE_DATE&filter=(REPORTDATE='<date>')&pageNumber=<n>&pageSize=500&sortColumns=SECURITY_CODE&sortTypes=1"`，值做 URL 编码。
- 首页读 `result.pages`，逐页取 `result.data`；空页结束。
- `REPORTDATE` 取前 10 位；`SECURITY_TYPE` 必须为 `A股`；代码非 6 位数字跳过。
- 同一 code 多行时保留 `UPDATE_DATE` 最大的一行。
- `reportPeriods`：最新已结束季度末向前取 4 个季度末 + 今年往前 4 个 `12-31`，`LinkedHashSet` 去重。
- 类加 `@Component`，公开 `@Autowired (UpstreamClient, @Value 端点)` 构造 + 包内可见测试构造（Task 7 注入依赖它）。

- [ ] **Step 4: 跑测试**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl data -am test -Dtest=ScreenFinanceSourceTest`
Expected: PASS。

- [ ] **Step 5: 提交**

```bash
git add data/src/main/java/com/investmentresearch/data/adapter/eastmoney/ScreenFinanceSource.java data/src/test/java/com/investmentresearch/data/adapter/eastmoney/ScreenFinanceSourceTest.java
git commit -m "feat(screening): 东财业绩报表整期抓取"
```

---

### Task 6: `ScreenSnapshotAdapter`（端口实现）

**Files:**
- Create: `data/src/main/java/com/investmentresearch/data/adapter/eastmoney/ScreenSnapshotAdapter.java`
- Test: `data/src/test/java/com/investmentresearch/data/adapter/eastmoney/ScreenSnapshotAdapterTest.java`
- Modify: `app/src/main/java/com/investmentresearch/app/config/AssistantConfig.java`（注册）
- Modify: `app/src/test/java/com/investmentresearch/app/AssistantWiringTest.java`
- Modify: `app/src/test/java/com/investmentresearch/app/TradingWiringTest.java`

**Interfaces:**
- Consumes: `ScreenSnapshotStore`、`StockScreen.screen(...)`、Task 2 的 `ScreenStocksTool`。
- Produces: `ScreenSnapshotAdapter implements StockScreenPort`；测试构造 `(ScreenSnapshotStore store, Clock clock)`。

- [ ] **Step 1: 写失败测试**

```java
@Test void empty_quote_table_fails_with_sync_hint()
@Test void quote_only_query_works_when_finance_table_is_empty()
@Test void finance_query_fails_when_finance_table_is_empty()
@Test void result_carries_latest_trade_date_and_sources()
```

- [ ] **Step 2: 跑测试确认失败**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl data -am test -Dtest=ScreenSnapshotAdapterTest`
Expected: 类不存在。

- [ ] **Step 3: 实现**

```java
@Component
public class ScreenSnapshotAdapter implements StockScreenPort {
    // loadQuotes -> 空则 failure("筛选失败：行情快照尚未同步")
    // loadFinance；asOf=latestTradeDate；fetchedAt=latestFetchedAt
    // return StockScreen.screen(query, quotes, finances, asOf, fetchedAt, LocalDate.now(clock))
}
```

生产构造用 `Clock.system(ZoneId.of("Asia/Shanghai"))`，测试可注入固定 Clock。

- [ ] **Step 4: 注册工具与计数**

`AssistantConfig.toolRegistry` 增加 `StockScreenPort stockScreen` 参数，在 `screen_candidates` 后注册 `new ScreenStocksTool(screen, stockScreen, schemas)`。
`AssistantWiringTest` 列表在 `screen_candidates` 后插入 `screen_stocks`；`TradingWiringTest` 改为 34 / 38（交易 registry 由聊天 registry `.plus(4)` 得到）。

- [ ] **Step 5: 跑测试**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl data -am test -Dtest=ScreenSnapshotAdapterTest`
Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl app -am test -Dtest=AssistantWiringTest,TradingWiringTest`
Expected: PASS。

- [ ] **Step 6: 提交**

```bash
git add data/src/main/java/com/investmentresearch/data/adapter/eastmoney/ScreenSnapshotAdapter.java data/src/test/java/com/investmentresearch/data/adapter/eastmoney/ScreenSnapshotAdapterTest.java app/src/main/java/com/investmentresearch/app/config/AssistantConfig.java app/src/test/java/com/investmentresearch/app/AssistantWiringTest.java app/src/test/java/com/investmentresearch/app/TradingWiringTest.java
git commit -m "feat(screening): 筛选端口读取本地快照并注册工具"
```

---

### Task 7: 每日同步与启动补跑

**Files:**
- Create: `data/src/main/java/com/investmentresearch/data/sync/ScreenDataSync.java`
- Modify: `app/src/main/resources/application.yml`
- Create: `app/src/test/resources/application.properties`
- Test: `data/src/test/java/com/investmentresearch/data/sync/ScreenDataSyncTest.java`

**Interfaces:**
- Consumes: `ScreenMarketSource.fetchAll()`、`ScreenFinanceSource.fetch(date)`/`reportPeriods(today)`、`ScreenSnapshotStore`、`TransactionTemplate`。
- Produces: `ScreenDataSync.sync()`；`@Scheduled(cron="0 30 15 * * MON-FRI", zone="Asia/Shanghai") daily()`；`@EventListener(ApplicationReadyEvent) catchUp()`。

- [ ] **Step 1: 写失败测试**

```java
@Test void sync_replaces_quotes_and_upserts_all_finance_periods()
@Test void quote_fetch_failure_leaves_both_tables_untouched()
@Test void one_bad_finance_period_still_writes_the_others()
@Test void catch_up_runs_only_when_data_is_older_than_three_days()
@Test void disabled_sync_never_calls_upstream()
```

- [ ] **Step 2: 跑测试确认失败**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl data -am test -Dtest=ScreenDataSyncTest`
Expected: 类不存在。

- [ ] **Step 3: 实现**

- 先抓行情；失败直接返回，不动库。
- 再逐期抓财务，单期失败收集错误继续；全部失败则整体放弃（行情也不写）。
- 成功后在**一个事务**里 `replaceQuotes` + `upsertFinance`；`fetchedAt` 用 `LocalDateTime.now(clock)` 格式化 `yyyy-MM-dd HH:mm:ss`。
- `trade_date` 已由 source 从 `f124` 得到；sync 只校验行情列表非空。
- `catchUp()`：`enabled && (latestTradeDate == null || latestTradeDate < today.minusDays(3))` 才跑；`daily()` 同样先看 `enabled`。
- 构造参数：包内可见 `(ScreenMarketSource market, ScreenFinanceSource finance, ScreenSnapshotStore store, TransactionTemplate tx, Clock clock, boolean enabled)`；生产 `@Autowired` 构造取 `PlatformTransactionManager`（项目没有 `TransactionTemplate` Bean，照 `StockMasterSync` 自己 `new TransactionTemplate(manager)`）并带 `@Value("${app.screen.sync-enabled:true}")`，委托给测试构造。生产 Clock 用 `Clock.system(ZoneId.of("Asia/Shanghai"))`。

- [ ] **Step 4: 配置**

`application.yml` 的**已有 `app:` 块内**追加（不要新起第二个 `app:` 根键）：

```yaml
  screen:
    sync-enabled: ${APP_SCREEN_SYNC_ENABLED:true}
```

新建 `app/src/test/resources/application.properties`，内容只有一行 `app.screen.sync-enabled=false`（`application.properties` 优先于 `application.yml`，不会遮掉主配置）。

- [ ] **Step 5: 跑测试**

Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl data -am test -Dtest=ScreenDataSyncTest`
Run: `env DEEPSEEK_API_KEY= ./mvnw -o -q -pl app -am test -Dtest=AssistantWiringTest,TradingWiringTest`
Expected: PASS，且测试启动时没有上游请求（`sync-enabled=false`）。

- [ ] **Step 6: 提交**

```bash
git add data/src/main/java/com/investmentresearch/data/sync/ScreenDataSync.java data/src/test/java/com/investmentresearch/data/sync/ScreenDataSyncTest.java app/src/main/resources/application.yml app/src/test/resources/application.properties
git commit -m "feat(screening): 每日 15:30 同步筛选数据"
```

---

### Task 8: skill、prompt 与文档同步

**Files:**
- Modify: `skills/stock_screening/SKILL.md`
- Modify: `core/src/main/resources/prompts/trading.md`
- Modify: `README.md`、`CLAUDE.md`、`docs/handover/*.md`（API_AND_INTERFACE、MODULE_DETAILS、ARCHITECTURE、DATA_AND_DATABASE、TESTING_AND_QUALITY、CONFIGURATION_AND_DEPLOYMENT、DIRECTORY_GUIDE）
- Modify: `docs/superpowers/specs/2026-11-09-parameterized-screening-design.md`（状态改为「已实现」）

- [ ] **Step 1: skill**

在 `skills/stock_screening/SKILL.md` 加一节「基本面条件筛选用 `screen_stocks`」，给 2 个示例（低估值+高 ROE；现金流连续为正+成长），写明：只传相关条件、缺值不满足、结果只是名单不是买入信号、行情为上一交易日收盘。

- [ ] **Step 2: trading prompt**

在 `core/src/main/resources/prompts/trading.md` 的选股段落加一句：需要低估值/高 ROE/现金流质量时用 `screen_stocks`，否则仍用 `screen_candidates`；买入仍需「好公司 + 好价格」。

- [ ] **Step 3: 文档数字**

更新：schema 39、聊天 34、交易 38；业务表 44（+2 系统表）；Flyway V1–V14；同步时间 15:30 与开关 `app.screen.sync-enabled`；新类与数据流；测试用例数以实际 `verify` 输出为准；目录文件数以 `find` 统计为准。

- [ ] **Step 4: 全量验证**

```bash
export JAVA_HOME=/c/Users/dudu/.jdks/ms-21.0.10
env DEEPSEEK_API_KEY= ./mvnw verify
./mvnw -q spotless:check
```

Expected: BUILD SUCCESS；spotless 退出 0。

- [ ] **Step 5: 提交**

```bash
git add README.md CLAUDE.md skills/stock_screening/SKILL.md core/src/main/resources/prompts/trading.md docs/handover docs/superpowers/specs/2026-11-09-parameterized-screening-design.md docs/superpowers/plans/2026-11-09-parameterized-screening.md
git commit -m "docs(screening): 参数化筛选的 skill、prompt 与交接文档"
```

注意：不要 `git add -A`，工作区里有用户此前对 `AgentEngineTest` 的未提交修改，与本功能无关。

---

## 手工验收（合并前做一次）

1. `APP_API_TOKEN=… APP_TRADING_ENABLED=false java -jar app/target/…jar` 启动，等启动日志出现同步完成或跳过。
2. `curl` 问「找 PE 低于 15、ROE 高于 12、经营现金流连续 3 年为正的股票」，确认回答逐条带 `[[quote:…]]` / `[[finance:…]]` 且引用可点开。
3. 问一个不传条件的问题，确认走量化筛选且候选带 `score`。

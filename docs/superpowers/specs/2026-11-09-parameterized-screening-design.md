# 全市场参数化筛选（`screen_stocks`）设计

日期：2026-11-09 · 状态：已实现

## 1. 为什么做

现有 `screen_candidates` 是固定的量价筛选：按当日成交额取候选池，再按趋势/动量/位置/量能打一个 −10～+10 的分。它无法回答「帮我找一批 PE 低、ROE 稳定、经营现金流真实的公司」——用户只能让 Agent 对候选逐只查财务，既慢又受候选池限制（今天盘前 5,578 只里只有 44 只过了「当日成交额 ≥ 1 亿」，等于用「开盘一分钟谁最热」决定研究范围）。

目标：新增一个**参数完全由 Agent 按问题定制**的全市场筛选工具。传了哪些条件就按哪些条件筛，没传的条件不参与；不传任何条件时退回现有量化逻辑。

## 2. 目标

- Agent 可以用结构化条件筛全市场 A 股：估值、盈利、成长、现金流质量、规模、量价。
- 条件之间是 AND 硬过滤；缺数据的股票视为不满足，不用 0 或均值顶替。
- 结果支持多字段排序 + 截断，输出每只股票的指标值、所属报告期和可引用来源 id。
- 不传条件时行为与 `screen_candidates` 一致（成交额候选池 → 量价打分 → 每板块最多 4 只）。

## 3. 非目标 / 反目标

- 不做加权综合评分，不输出「推荐买入」；排序不等于优劣判断。
- 不建除 `screen_quote` / `screen_finance` 两张快照表之外的全市场财务数据库，也不在查询时逐只打上游取数；每日 15:30 同步与启动补跑已采纳（见 §5.1），工具查询只读本地快照。
- 不做行业分类匹配、不做自由表达式/DSL、不接受模型传字段名以外的文本。
- 不做回测，不承诺任何收益。
- 不改 Python 金标准：新工具是 Java 独有，schema 手写，`ToolSchemasTest` 注明。

## 4. 工具契约

工具名 `screen_stocks`，注册给聊天 Agent 与交易 Agent。三个顶层参数：

```json
{
  "filters": [
    {"field": "pe", "op": "<=", "value": 20},
    {"field": "roe", "op": ">=", "value": 12},
    {"field": "ocf_positive_years", "op": ">=", "value": 3}
  ],
  "sort": [
    {"field": "roe", "order": "desc"},
    {"field": "market_cap", "order": "desc"}
  ],
  "limit": 20
}
```

- `filters`：可选数组，最多 10 条，全部 AND。
- `sort`：可选有序数组，最多 3 条，按顺序逐级比较；`order` 缺省 `desc`；字段为 null 的股票排在所有非 null 之后（升序降序都一样），同为 null 再按下一键比较；全部相等时按代码升序兜底。
- `limit`：1..50，默认 20。
- `filters` 为空或缺失：忽略 `sort`，直接透传 `screen_candidates` 的结果并额外加 `mode: "quant"`（候选仍是量化视图，含 `score`/`reasons`/`risks`，不重排成筛选视图）；`limit` 钳到 3..30，`min_amount_yi` 用默认 1.0。
- 未知 `field` / `op` / 非法值：整次调用失败，错误信息列出合法枚举，不做静默忽略。

### 4.1 指标字段与口径

| field | 含义 | 来源 | 口径与缺失规则 |
| --- | --- | --- | --- |
| `pe` | 市盈率（动态） | 东财行情 `f9` | ≤0 视为缺失（亏损股不因 `pe_max` 入选） |
| `pb` | 市净率 | 东财行情 `f23` | ≤0 视为缺失 |
| `ps` | 静态市销率 | 总市值 ÷ 最近年度营业总收入 | 最近年度营收 ≤0 或缺失 → 缺失 |
| `market_cap` | 总市值（亿元） | 东财行情 `f20` / 1e8 | 缺失 → 该行跳过 |
| `price` | 最新价（元） | 东财行情 `f2` | 缺失/停牌 → 该行跳过 |
| `chg_pct` | 当日涨跌幅（%） | 东财行情 `f3` | — |
| `turnover` | 换手率（%） | 东财行情 `f8` | — |
| `amount` | 当日成交额（亿元） | 东财行情 `f6` / 1e8 | 只建议作流动性门槛 |
| `roe` | 加权 ROE（%） | 业绩报表 `WEIGHTAVG_ROE` | 报告期累计，非年化 |
| `gross_margin` | 毛利率（%） | `XSMLL` | 银行等为 null → 缺失 |
| `net_margin` | 归母净利率（%） | `PARENT_NETPROFIT ÷ TOTAL_OPERATE_INCOME × 100` | 营收 ≤0 → 缺失 |
| `revenue_growth` | 营收同比（%） | `YSTZ` | 报告期累计同比 |
| `profit_growth` | 归母净利同比（%） | `SJLTZ` | 报告期累计同比 |
| `ocf_per_share` | 每股经营现金流（元） | `MGJYXJJE` | 报告期累计 |
| `ocf_to_profit` | 经营现金流/净利润（倍） | `MGJYXJJE ÷ BASIC_EPS` | EPS ≤0 → 缺失 |
| `ocf_positive_years` | 最近 N 个年度经营现金流为正的年数 | 最近 3 个年度报告 `MGJYXJJE` | 已知年度数 < 条件值 → 不满足 |
| `boards` | 板块 | 6 位代码前缀 | 仅支持 `in`，值：沪市主板/深市主板/创业板/科创板；前缀 600/601/603/605、000/001/002/003、300/301、688/689，其余为「其他」 |

数值字段支持 `>`、`>=`、`<`、`<=`、`=`；`boards` 只支持 `in`（值数组）。

行情类字段（price / chg_pct / amount / turnover / pe / pb / market_cap / industry）都来自每日同步的收盘快照；盘中查询拿到的是上一交易日收盘值，响应里的 `as_of` 会标明。

板块用新写的 `StockScreen.boardOf` 按 6 位代码前缀计算；不复用 `Screening.boardOf`，后者只认 `sh`/`sz` 前缀，传 6 位代码会落到「其他」。

默认剔除：名称含 `ST`/`退` 的股票、无报价（price 为 null 或 ≤0）的行。不额外剔除新股（N/C）和无成交股票——用户没传流动性条件就不加。`universe.excluded` 按这两类计数。

`sort` 的合法字段为同一张表中除 `boards` 外的全部字段。

### 4.2 报告期选择

- 每只股票取「已披露的最新报告期」：按 2026-09-30、2026-06-30、2026-03-31、2025-12-31…… 倒序取第一份有该股票数据的报告。
- 历年现金流固定取最近 3 个年度报告（`YYYY-12-31`）。
- `report_date` 随每条候选返回，页面/回答必须按这个日期引用。

### 4.3 响应形状

```json
{
  "mode": "filters",
  "as_of": "2026-11-06",
  "filters": [ ... ],
  "sort": [ ... ],
  "universe": {"scanned": 5563, "after_filters": 37, "excluded": {"ST/退市": 91, "无报价": 3}},
  "candidates": [
    {"code": "600000", "name": "浦发银行", "board": "沪市主板",
     "industry": "银行Ⅱ", "price": 9.94, "market_cap": 2917.5,
     "pe": 6.2, "pb": 0.54, "ps": 1.8, "roe": 8.07, "gross_margin": null,
     "net_margin": 38.0, "revenue_growth": 2.42, "profit_growth": 2.2,
     "ocf_per_share": 14.59, "ocf_to_profit": 7.52, "ocf_positive_years": 3,
     "report_date": "2026-09-30"}
  ],
  "notes": ["缺少的指标按不满足处理", "ROE 与增速为报告期累计值"]
}
```

`sources`：每只候选都附 `quote:<code>:<trade_date>`（返回里展示了价格/估值，模型引用时不能变成未知 id）；有财务数据时再附 `finance:<code>:<report_date>`。`as_of` 为 `trade_date`。

`industry` 来自行情快照 `f100`（2026-11-09 验证可用，如「饰品」「专业工程」），只做展示，不参与筛选。

## 5. 数据来源与落库

两个上游接口，都是东财公开 JSON（项目已有同源依赖，无需 key）：

- **行情快照**：`push2.eastmoney.com/api/qt/clist/get`，`fs=m:0+t:6,m:0+t:80,m:1+t:2,m:1+t:23`（沪深主板 + 创业板 + 科创板，不含北交所），`pz=100` 分页，约 56 页；字段 `f2,f3,f6,f8,f9,f12,f14,f20,f23,f100,f124`。
- **财务报告**：`datacenter-web.eastmoney.com/api/data/v1/get`，`reportName=RPT_LICO_FN_CPD`，按 `REPORTDATE` 过滤，只取上表用到的列，`pageSize=500`，单期约 12–24 页；只保留 `SECURITY_TYPE=A股`，按 `SECURITY_CODE` 去重（多行取 `UPDATE_DATE` 最新）。

### 5.1 每天同步一遍

**15:30（Asia/Shanghai）一次同步**（`@Scheduled`，周一至周五），一次跑完两份数据：

1. 抓全市场行情快照 → **事务内整表替换** `screen_quote`（DELETE + 批量 INSERT）：退市/停牌不再出现的代码不会留下旧行。
2. 抓最新 4 个季报 + 最近 4 个年报候选（去重后 7 个报告期左右；`ocf_positive_years` 每只股票取最近 3 个有数据的年度——多抓 1 个年度是为了在最新年报还没披露时仍有 3 年可比）→ upsert `screen_finance`（`(code, report_date)` 主键，只增改已同步的报告期，不删历史）。

`trade_date` 取本批行情 `f124` 的最大值换算成 Asia/Shanghai 的日期，**不用系统日期**：节假日同步时 `f124` 仍是上一交易日，归档日期不会错。

启动补跑：表为空，或最新 `trade_date` 比今天早 3 个自然日以上时，启动后补跑一次（3 天覆盖周末和常见短假，不依赖交易日历）；正常每天的写入仍然只有 15:30 这一遍。同步开关 `app.screen.sync-enabled`（默认 true），测试环境置 false，避免 `@SpringBootTest` 启动时打上游。

工具查询**只读这两张表**，不访问上游。上游挂了只影响同步，工具照常用旧数据并在 `as_of` 里标明日期。

### 5.2 表结构（V14）

- `screen_quote(code PK, name, industry, price, chg_pct, amount_yi, turnover, pe, pb, total_cap_yi, trade_date, fetched_at)`
- `screen_finance(code, report_date, eps, revenue, net_profit, roe, gross_margin, revenue_yoy, profit_yoy, ocf_per_share, update_date, fetched_at, PK(code, report_date))`
- 派生字段（`ps`、`net_margin`、`ocf_to_profit`）查询时计算，不落库。
- 行情不保留历史（每天覆盖）；需要回测另起需求。

### 5.3 时效

盘中查询拿到的是**上一交易日收盘**的行情：`price` 是收盘价，`chg_pct` / `amount` / `turnover` 是那一整天的值，PE / PB / 市值按收盘价算。响应必须带 `as_of`（`trade_date`），工具描述也写明这一点。盘前交易 Agent 用的正好是上一交易日收盘，与它的时间点一致。

## 6. 失败与降级

- 同步失败（行情或财务）→ 保留旧数据，记 WARN 日志，页面/工具不感知；下一次 15:30 重试。
- 行情表为空 → 返回失败「行情快照尚未同步」，不返回空名单冒充结果。
- 财务表为空：只用行情的查询照常工作；条件或排序需要财务字段时才失败「财务数据尚未同步」（由 `StockScreen` 判断是否需要财务）。
- 某只股票缺某指标 → 该指标为 null，条件判为不满足；不因个别股票缺数据让整次查询失败。
- 没有任何候选 → 正常成功，返回空 `candidates` 与 `universe` 统计，提示可放宽条件。
- 参数非法 → 失败并列出合法取值。
- 数据落后（`trade_date` 比今天早 3 个自然日以上）→ 正常返回，`notes` 里提示「行情为 X 收盘数据」。

## 7. 代码落点

| 层 | 文件 | 职责 |
| --- | --- | --- |
| core 纯逻辑 | `core/research/StockScreen.java` | 校验条件、合并行情与财务、过滤、多级排序、截断；无 IO，单测覆盖 |
| core 端口 | `core/port/StockScreenPort.java` | `ToolResult screen(StockScreenQuery query)` |
| core 工具 | `core/tool/ScreenStocksTool.java` | schema、参数解析与钳位，委托端口 |
| core 模型 | `core/domain/screen/StockScreenQuery.java` 等 | filters/sort 的结构 |
| data 同步 | `data/sync/ScreenDataSync.java` | 15:30 一次同步行情 + 财务，启动补跑，受 `app.screen.sync-enabled` 控制 |
| data 抓取 | `data/adapter/eastmoney/ScreenMarketSource.java`、`ScreenFinanceSource.java` | clist / RPT_LICO_FN_CPD 分页与解析 |
| data 持久化 | `data/persistence/ScreenSnapshotStore.java` | `screen_quote` / `screen_finance` 的 upsert 与读取（`JdbcTemplate`） |
| data 端口实现 | `data/adapter/eastmoney/ScreenSnapshotAdapter.java` | 读表 + 计算派生字段，实现 `StockScreenPort` |
| 迁移 | `V14__screen_snapshot.sql` | 两张表 |
| 资源 | `tool-schemas.json` 第 39 条 | 手写 schema |
| 装配 | `AssistantConfig`（聊天 34 个）、`TradingConfig`（交易 38 个） | 注册工具 |

## 8. Prompt / skill 同步

- `skills/stock_screening/SKILL.md`：新增「需要基本面条件时用 `screen_stocks`」一节，给出 2 个调用示例；强调量化分与筛选条件都只是名单，不是买入信号。
- `prompts/trading.md`：盘前找候选时，若需要「低估值/高 ROE/现金流好」，可用 `screen_stocks` 代替 `screen_candidates`；每笔买入仍必须给出好公司 + 好价格。
- schema 的 `description` 写清：只传与问题相关的条件；ROE/增速为报告期累计；负 PE/PB 视为缺失。

## 9. 测试矩阵

- `StockScreenTest`（core）：AND 过滤、缺数据=不满足、`boards in`、6 位代码板块映射、多级排序、null 排最后、代码兜底、limit 截断、空 filters 走量化路径、非法字段/操作符报错文案。
- `ScreenStocksToolTest`：schema 存在、参数钳位、错误透传、空行情表失败、只缺财务表时的分支。
- `ScreenMarketSourceTest` / `ScreenFinanceSourceTest`（data，WireMock）：分页拼接、`f124` 换算 `trade_date`、最新报告期选择、年度现金流合并、去重。
- `ScreenDataSyncTest`：一次同步同时写两张表、整表替换删除旧代码、单期失败不影响已成功部分、启动补跑条件、节假日 `trade_date` 取 `f124`、`sync-enabled=false` 时不打上游。
- `ScreenSnapshotStoreTest`：upsert 覆盖、财务按 `(code, report_date)` 去重、读取派生字段。
- `ToolSchemasTest`：39 条。
- `TradingWiringTest` / `AssistantWiringTest`：聊天 34、交易 38。
- `ToolSchemaParityTest`：Python schema 对齐不受影响（新工具不在 Python 集合里）。

## 10. 文档同步

`README`、`CLAUDE.md`（工具数 34/38/39、数据表与同步时间）、`API_AND_INTERFACE.md`（工具表与 schema 例外）、`MODULE_DETAILS.md`（新类）、`ARCHITECTURE.md`（同步数据流）、`DATA_AND_DATABASE.md`（`screen_quote`/`screen_finance`、15:30 同步、时效说明）、`TESTING_AND_QUALITY.md`（用例数）、`CONFIGURATION_AND_DEPLOYMENT.md`（同步开关/时间）、`skills/stock_screening/SKILL.md`。

## 11. 已知限制（待确认）

- 资产负债率、股息率、商誉占比没有验证过的全市场批量来源，第一版不含；需要时再单独找接口。
- 行情每天只同步一次，盘中查询用的是上一交易日收盘；想做盘中实时筛选，需要再加一次现抓覆盖。
- `trade_date` 依赖行情 `f124`；若该字段某天不返回，退化为系统日期并记 WARN（节假日可能标错一天）。
- `ROE`、`revenue_growth`、`profit_growth` 是报告期累计值，不同公司披露的报告期可能不同（有的还在 2026-06-30），横向比较有偏差。
- 东财「业绩报表」是快报口径，后续可能被正式财报修订；本工具只取当前值。
- 北交所不在行情源里，第一版不支持。
- 上游接口为非公开接口，字段或限速变化会直接导致同步失败；失败信息会明确指向数据源。

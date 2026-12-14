# 数据源登记与许可清单

代码里的唯一登记表是 `com.investmentresearch.core.datasource.DataSourceCatalog`。
页面通过 `GET /api/data-sources` 读取同一份内容。本文是给维护者的对照和待办，不是法律意见。

公开页面固定显示：**仅供个人参考，数据可能延迟**。这句话只提示风险，不能代替授权。

许可状态只有三类：

| 状态 | 含义 |
| --- | --- |
| `needs_agreement` | 页面或未授权接口抓取。仓库里没有许可记录。公开展示前需要书面授权，或关掉该源。 |
| `unknown` | 有密钥的官方搜索接口。调用本身受服务条款约束，但搜索结果能否在公开页面展示还没核对。 |
| `internal` | 本系统自己的计算或档案，不向第三方取数。 |

雪球 `XQ_TOKEN` 只出现在环境变量示例里，**没有任何代码读取它**，所以下面没有雪球这一条。

## 怎么关掉一个源

`APP_SOURCES_DISABLED`（或 `app.sources.disabled`）填注册表 id，逗号或空白分隔。未知 id 会让应用启动失败，避免拼错了还以为已经关掉。

```bash
export APP_SOURCES_DISABLED=cls-news,cctv-xinwen,legulegu-breadth
```

只关 `upstream=true` 的 id。`web-search`、`overseas-indices`、`review-market` 是展示用汇总，真正发请求的是下面表里的上游。关掉之后适配器收到「数据源已关闭：<id>」，不再访问该主机。

同一主机两次请求的最小间隔是 `APP_SOURCES_MIN_INTERVAL_MS`，默认 **300** 毫秒。乐咕在登记表里单独写成至少 **1000** 毫秒，生产客户端会取两者中较大的值。测试里直接 `new RestClientUpstreamClient()` 的回放不带间隔，避免把录制用例拖慢。

## 上游一览

| id | 名称 | 数据 | 端点 | 刷新 / 缓存 | 延迟（展示给用户） | 许可 |
| --- | --- | --- | --- | --- | --- | --- |
| `sina-quote` | 新浪财经 | 指数快照、盘中报价、港股指数 | `hq.sinajs.cn/list=` | 不缓存。模拟盘默认 10 秒一批，最多 20 只 | 盘中延迟数秒至数十秒 | needs_agreement |
| `sina-finance` | 新浪财经 | 财报三表 | `quotes.sina.cn` `getFinanceReport2022` | 入库 7 天；空表 30 分钟重试 | 报告期数据，缓存最长 7 天 | needs_agreement |
| `sina-spot` | 新浪财经 | 全市场快照 | `vip.stock.finance.sina.com.cn` `Market_Center.getHQNodeData` | 筛选结果缓存 15 分钟；最多 80 页 × 100 只 | 快照，筛选缓存 15 分钟 | needs_agreement |
| `eastmoney-clist` | 东方财富 | 股票代码与简称 | `push2test.eastmoney.com/api/qt/clist/get` | 每天 06:00；空表时首次查询懒加载 | 名单每日刷新 | needs_agreement |
| `eastmoney-f10` | 东方财富 | 概况、主营、股东 | `emweb.securities.eastmoney.com/PC_HSF10/` | 概况 30 天；主营按报告期；股东约 24 小时 | 见各引用 | needs_agreement |
| `eastmoney-datacenter` | 东方财富 | 分红、回购、解禁、质押、增减持、预告、调研、同业、估值 | `datacenter-web.eastmoney.com/api/data/v1/get` | 同业和估值约 6 小时，其余约 24 小时 | 披露数据，缓存约 6–24 小时 | needs_agreement |
| `eastmoney-announcement` | 东方财富 | 公告 | `np-anotice-stock.eastmoney.com/api/security/ann` | 约 6 小时，本地保留约 400 天 | 公告缓存约 6 小时 | needs_agreement |
| `eastmoney-report` | 东方财富 | 研报列表 | `reportapi.eastmoney.com/report/list` | 约 24 小时，最多 30 篇 | 研报列表缓存约 24 小时 | needs_agreement |
| `eastmoney-kline` | 东方财富 | 个股/指数日线 | `push2his.eastmoney.com/api/qt/stock/kline/get` | K 线面板当天最多两次；筛选日线随筛选缓存 15 分钟 | 日线，盘中最后一根可能未收盘 | needs_agreement |
| `eastmoney-limitup` | 东方财富 | 涨停池 | `push2ex.eastmoney.com/getTopicZTPool` | 不跨问题缓存 | 盘中会变 | needs_agreement |
| `eastmoney-news` | 东方财富 | 财经快讯 | `np-weblist.eastmoney.com` `getFastNewsList` | 不跨问题缓存 | 快讯 | needs_agreement |
| `tencent-kline` | 腾讯证券 | 指数日线、个股前复权、美股指数 | `web.ifzq.gtimg.cn` `fqkline` / `usfqkline` | K 线优先走这里，同一只当天最多两次 | 日线 | needs_agreement |
| `ths-sector` | 同花顺 | 行业板块一览 | `q.10jqka.com.cn/thshy/` 页面分页 | 行业轮动缓存 10 分钟；大盘问题不缓存；最多 60 页 | 板块页 | needs_agreement |
| `ths-board` | 同花顺 | 板块日线 | `d.10jqka.com.cn/v6/line/bk_*/01/last.js` | 随行业轮动 10 分钟；复盘另有 15 分钟 | 板块日线 | needs_agreement |
| `ths-management` | 同花顺 | 管理层 | `basic.10jqka.com.cn/mapp/.../a_manager_introduce.json` | 约 7 天 | 管理层缓存约 7 天 | needs_agreement |
| `cls-news` | 财联社 | 电报 | `www.cls.cn/v1/roll/get_roll_list` | 不跨问题缓存，每次约 20 条 | 按发布时间 | needs_agreement |
| `legulegu-breadth` | 乐咕乐股 | 涨跌家数 | `legulegu.com/stockdata/market-activity` | 不跨问题缓存；请求间隔至少 1 秒 | 以页面统计时刻为准 | needs_agreement |
| `cctv-xinwen` | 央视网 | 新闻联播文字稿 | `tv.cctv.com/lm/xwlb/day/`，再逐条抓正文 | 不缓存。每次今天和昨天 | 晚间播出，常看前一日 | needs_agreement |
| `baidu-search` | 百度千帆 | 联网搜索（优先） | `qianfan.baidubce.com/v2/ai_search/web_search` | 不缓存 | 检索时刻，网页可能更早 | unknown |
| `deepseek-search` | DeepSeek | 联网搜索（回落） | `api.deepseek.com/v1/tools/search` | 不缓存。只关这条路径，不影响对话模型 | 检索时刻，网页可能更早 | unknown |

展示用、不能单独当开关的 id：`overseas-indices`（美股=腾讯，港股=新浪）、`web-search`（具体网页）、`review-market`（复盘日线）、`internal-rules`、`internal-memory`、`internal-judgment`、`internal-review`。

引用 id 前缀由登记表映射到来源名称。例如 `finance:` → 新浪财经，`market:trend:` → 腾讯证券（指数日线实际走腾讯，不是新浪），`research:` 后接六位代码是东财机构调研，后接日期是本系统的每日判断。

## 请求频率（2026-12-01 对照代码）

全局客户端（`RestClientUpstreamClient`）：连接/读取 60 秒，IO 错误和 5xx 最多再试一次，退避 500 毫秒，**全局最多 4 个并发**。User-Agent 伪装成 Chrome，运行时不读 robots.txt。生产 Bean 在此之上加同一主机的最小间隔（默认 300 毫秒）。

仍然偏勤的路径：

| 路径 | 现在怎么打 | 和礼貌抓取的差距 |
| --- | --- | --- |
| 大盘 `get_market_overview` | 工具层不缓存。每次问题打新浪指数、乐咕、腾讯 4 条指数日线、同花顺板块分页、东财涨停、财联社 | 同花顺分页和乐咕会在每个大盘问题里重来。间隔只能把突发拉开，不能减少次数 |
| 新闻 `get_news_events` | 不缓存。财联社、东财快讯各 1 次；新闻联播今天+昨天，目录之外逐条抓正文 | 央视是请求次数最多的来源。公开演示前建议关掉 `cctv-xinwen`，或接受每问几十次请求 |
| 选股 `screen_candidates` | 新浪快照最多 80 页，然后每只候选再要东财日线（最多 10 个线程，实际并发仍是 4）。结果缓存 15 分钟 | 80 页 × 300 毫秒约 24 秒，这是故意放慢。仍远高于「偶尔看一眼」 |
| 股票主表 | 每天 06:00 约五十多页，失败不覆盖旧表 | 一天一次，间隔之后大约十几秒，可以接受 |
| 模拟盘报价 | 交易时段每 10 秒 1 次批量请求，不是一只股票一次 | 大约每分钟 6 次打到 `hq.sinajs.cn`。要再慢就加大 `app.trading.poll-seconds` |
| 日 K 面板 | 腾讯优先、东财兜底；同一只当天最多两次（15:00 后再刷） | 这是比较克制的路径 |
| 财报、F10、datacenter、公告、研报、管理层 | SQLite 缓存，见上表 | 按公司按需，重复问同一家不会连打 |

行业轮动、复盘有 10 分钟 / 15 分钟进程内缓存。大盘和新闻没有这层缓存，因为工具被标成时效数据（`UNCACHED_TOOLS`）。这次没有把它们改成跨问题缓存，避免把盘中数字冻住；要用频率换新鲜度，调大 `APP_SOURCES_MIN_INTERVAL_MS`。

## robots.txt（2026-12-01 实测）

| 主机 | 结果 | 跟当前抓取的关系 |
| --- | --- | --- |
| `hq.sinajs.cn/robots.txt` | 403，正文 Forbidden | 没有可读规则，不能据此认为允许 |
| `finance.sina.com.cn/robots.txt` | 200，正文几乎为空 | 只作 Referer，不是数据主机 |
| `quotes.sina.cn`、`vip.stock.finance.sina.com.cn`、`q.10jqka.com.cn`、`tv.cctv.com` | 404 | 没有协议 |
| `www.eastmoney.com/robots.txt` | `Allow: /` | 只覆盖官网，不覆盖 `push2his` 等接口主机 |
| `push2his.eastmoney.com/robots.txt` | `User-agent: *` / `Disallow: /` | **日线接口明确拒绝抓取**。公开使用前应取得授权，或 `APP_SOURCES_DISABLED=eastmoney-kline`。关掉后筛选的个股日线和 K 线兜底会失败；腾讯日线仍可用 |
| `datacenter-web.eastmoney.com/robots.txt` | 接口返回「url 格式异常」 | 不是爬虫协议 |
| `gu.qq.com/robots.txt` | `Disallow: /` | 日线请求打在 `web.ifzq.gtimg.cn`，该主机没有 robots 正文。`gu.qq.com` 只作 Referer |
| `web.ifzq.gtimg.cn/robots.txt` | JSON「No dispatch info」 | 没有爬虫协议 |
| `www.cls.cn/robots.txt` | 只禁止校验文件和图片，无 Crawl-delay | 电报接口不在禁止列表里，也不等于允许转载 |
| `legulegu.com/robots.txt` | 允许 `/stockdata` 首页；没有单独禁止 `market-activity`。Googlebot 段有 `Crawl-delay: 1` | 代码把该源的最小间隔定为 1 秒。页面抓取仍是 needs_agreement |

没有一家在仓库里留下过授权合同或 API 许可。

## 维护者核对清单

对每一行 `needs_agreement` / `unknown` 的上游，公开给别人看之前做完这些事。做完把结果记在仓库外（合同、邮件），不要把密钥或合同正文提交进来。

- [ ] `sina-quote`：向新浪确认 `hq.sinajs.cn` 的报价、指数、港股能否在你的产品里展示；确认允许的频率。不允许就关闭。
- [ ] `sina-finance`：确认财报接口的再分发范围。财报原文的权利在上市公司和披露媒体，接口方是否允许转载要单独问。
- [ ] `sina-spot`：确认全市场翻页（最多 80 页）是否允许。这是请求量最大的新浪路径。
- [ ] `eastmoney-clist`：确认股票列表接口。地址改到别的主机时，路径里仍要有 `/api/qt/clist/get` 才会被这个 id 关掉。
- [ ] `eastmoney-f10`：确认 F10 概况、主营、股东页面。
- [ ] `eastmoney-datacenter`：确认 datacenter 各 `RPT_*` 报表。同业、估值、分红、回购、解禁、质押、增减持、预告、调研都走这一条。
- [ ] `eastmoney-announcement`：确认公告列表。公告 PDF/正文的转载通常还要看交易所和上市公司的规则。
- [ ] `eastmoney-report`：确认研报列表。研报版权在券商，列表接口允许也不等于可以展示正文。
- [ ] `eastmoney-kline`：**优先处理。** `robots.txt` 是 `Disallow: /`。要么拿到东财书面许可，要么关闭，并确认筛选和 K 线兜底的降级可以接受。
- [ ] `eastmoney-limitup`：确认涨停池接口。
- [ ] `eastmoney-news`：确认快讯的转载范围和署名要求。
- [ ] `tencent-kline`：确认 `ifzq.gtimg.cn` 的 A 股、指数和美股 K 线。`gu.qq.com` 的 robots 是全面禁止，虽然请求不打在那台主机上，问的时候一起说明。
- [ ] `ths-sector`：确认行业板块 HTML 分页。大盘问题每次都会重抓，问清楚频率上限。
- [ ] `ths-board`：确认板块日线 `v6/line`。
- [ ] `ths-management`：确认管理层 JSON。
- [ ] `cls-news`：确认电报接口（带签名的 `get_roll_list`）能否在第三方产品展示，以及是否要求署名「财联社」。
- [ ] `legulegu-breadth`：确认 `market-activity` 页面。对方给 Googlebot 的间隔是 1 秒，代码已照这个下限做；再分发仍要书面确认。
- [ ] `cctv-xinwen`：确认新闻联播文字稿。每次提问会抓目录和多篇正文，公开演示建议先关掉，除非拿到授权并接受这个请求量。
- [ ] `baidu-search`：核对百度千帆搜索条款里「结果展示、缓存、转售」的条款。核对完把状态从 unknown 改成登记表里的结论（仍不要把密钥写进仓库）。
- [ ] `deepseek-search`：同样核对 DeepSeek 搜索条款。对话模型的 API 条款不能自动覆盖搜索结果。
- [ ] 决定公开展示时的总开关：没核对完的 id 放进 `APP_SOURCES_DISABLED`。
- [ ] 把 `APP_SOURCES_MIN_INTERVAL_MS` 调到对方书面允许的间隔；默认 300 毫秒只是比「无间隔连打」收敛，不是对方的承诺。
- [ ] 模拟盘若继续对访客开放，评估 `app.trading.poll-seconds`（默认 10 秒）是否还要再放慢。
- [ ] 页面上的「仅供个人参考，数据可能延迟」保留。它和角标上的来源名称、截至时间、延迟说明一起出现，但不能代替上面的授权。

核对时建议记：对方主体、联系人、允许的数据项、允许的展示场景、频率上限、署名格式、到期日。这些不要写进 git。

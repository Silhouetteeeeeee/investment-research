package com.investmentresearch.core.datasource;

import com.investmentresearch.core.datasource.DataSourceSpec.CitationRule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 全应用唯一的数据源登记。适配器、页面和 {@code docs/DATA_SOURCES.md} 都从这里取名称、延迟和许可状态。
 *
 * <p>许可字段只有三类：{@code needs_agreement}（抓取、仓库里没有授权记录）、{@code unknown}（有密钥的
 * 搜索接口，公开转载是否允许尚未核对）、{@code internal}（本系统自己的计算或档案）。
 */
public final class DataSourceCatalog {
    public static final String NOTICE = "仅供个人参考，数据可能延迟";
    public static final String NEEDS_AGREEMENT = "needs_agreement";
    public static final String UNKNOWN = "unknown";
    public static final String INTERNAL = "internal";

    private static final List<DataSourceSpec> ALL = List.of(
            spec(
                    "sina-quote",
                    "新浪财经",
                    "指数快照、个股盘中报价、港股指数",
                    "https://hq.sinajs.cn/list=",
                    "不缓存。模拟盘默认每 10 秒批量请求一次（最多 20 只）",
                    "盘中延迟数秒至数十秒，不缓存",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "单次请求批量取数。hq.sinajs.cn/robots.txt 返回 403，没有可读的爬取规则。",
                    List.of("hq.sinajs.cn"),
                    List.of(CitationRule.of("market:index:"))),
            spec(
                    "sina-finance",
                    "新浪财经",
                    "财报三表",
                    "https://quotes.sina.cn/cn/api/openapi.php/CompanyFinanceService.getFinanceReport2022",
                    "入库后 7 天；某表为空时 30 分钟重试",
                    "报告期数据，缓存最长 7 天",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "按公司按需抓取，有 SQLite 缓存。quotes.sina.cn/robots.txt 为 404。",
                    List.of("quotes.sina.cn", "getfinancereport2022"),
                    List.of(CitationRule.of("finance:"), CitationRule.of("finance_history:"))),
            spec(
                    "sina-spot",
                    "新浪财经",
                    "全市场 A 股快照",
                    "https://vip.stock.finance.sina.com.cn/quotes_service/api/json_v2.php/Market_Center.getHQNodeData",
                    "筛选结果进程内缓存 15 分钟；单次最多 80 页、每页 100 只",
                    "快照，筛选结果缓存 15 分钟",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "选股会连续翻页，是请求量最大的路径之一。该主机 robots.txt 为 404。",
                    List.of("vip.stock.finance.sina.com.cn"),
                    List.of(CitationRule.of("screen:spot:"), CitationRule.of("quote:"))),
            spec(
                    "eastmoney-clist",
                    "东方财富",
                    "A 股代码与简称",
                    "https://push2test.eastmoney.com/api/qt/clist/get",
                    "每天 06:00，空表时首次查询懒加载；一页 100 条",
                    "名单每日刷新",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "只在主表过期时翻完全市场，约五十多页。地址可用 app.stock-list-url 改，仍按路径识别。",
                    List.of("push2test.eastmoney.com", "/api/qt/clist/get"),
                    List.of()),
            spec(
                    "eastmoney-f10",
                    "东方财富",
                    "公司概况、主营构成、股东",
                    "https://emweb.securities.eastmoney.com/PC_HSF10/",
                    "概况 30 天；主营按报告期；股东约 24 小时",
                    "公司资料有本地缓存",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "页面数据，按公司按需抓取。",
                    List.of("emweb.securities.eastmoney.com", "pc_hsf10"),
                    List.of(
                            CitationRule.of("profile:", "概况缓存最长 30 天"),
                            CitationRule.of("segments:", "按报告期更新"),
                            CitationRule.of("shareholders:", "股东数据缓存约 24 小时"))),
            spec(
                    "eastmoney-datacenter",
                    "东方财富",
                    "分红、回购、解禁、质押、增减持、预告、调研、同业、估值",
                    "https://datacenter-web.eastmoney.com/api/data/v1/get",
                    "同业与估值约 6 小时，其余约 24 小时",
                    "披露数据，缓存约 24 小时",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "同一 datacenter 接口，报表名不同。robots.txt 不是爬虫协议，而是接口报错 JSON。",
                    List.of("datacenter-web.eastmoney.com", "/api/data/v1/get"),
                    List.of(
                            CitationRule.of("peers:", "同业对比缓存约 6 小时"),
                            CitationRule.of("valuation:", "估值缓存约 6 小时"),
                            CitationRule.of("dividends:"),
                            CitationRule.of("forecasts:"),
                            CitationRule.of("insider:"),
                            CitationRule.of("lockups:"),
                            CitationRule.of("pledges:"),
                            CitationRule.of("buybacks:"),
                            CitationRule.of("research-notes:"),
                            CitationRule.when("research:", "code"))),
            spec(
                    "eastmoney-announcement",
                    "东方财富",
                    "公司公告",
                    "https://np-anotice-stock.eastmoney.com/api/security/ann",
                    "缓存约 6 小时，本地保留约 400 天",
                    "公告缓存约 6 小时",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "公告原文在东财公告页。工具层不把公告放进会话缓存。",
                    List.of("np-anotice-stock.eastmoney.com", "/api/security/ann"),
                    List.of(CitationRule.of("announcement:"))),
            spec(
                    "eastmoney-report",
                    "东方财富",
                    "研报列表与观点",
                    "https://reportapi.eastmoney.com/report/list",
                    "缓存约 24 小时，最多 30 篇",
                    "研报列表缓存约 24 小时",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "只取列表摘要，不抓 PDF 正文。",
                    List.of("reportapi.eastmoney.com"),
                    List.of(CitationRule.of("analyst:"))),
            spec(
                    "eastmoney-kline",
                    "东方财富",
                    "个股与指数日线（筛选、复盘、K 线兜底）",
                    "https://push2his.eastmoney.com/api/qt/stock/kline/get",
                    "K 线面板当天最多两次（收盘后再刷）；筛选用的日线随筛选缓存 15 分钟",
                    "日线，盘中最后一根可能未收盘",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "2026-12-01 实测 push2his.eastmoney.com/robots.txt 为 Disallow: /。公开使用前应改授权源或关闭本项。",
                    List.of("push2his.eastmoney.com", "/api/qt/stock/kline/get"),
                    List.of(CitationRule.of("screen:daily:"))),
            spec(
                    "eastmoney-limitup",
                    "东方财富",
                    "涨停池",
                    "https://push2ex.eastmoney.com/getTopicZTPool",
                    "不跨问题缓存",
                    "盘中会变，不跨问题缓存",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "大盘问题每次都会打一次。",
                    List.of("push2ex.eastmoney.com", "gettopicztpool"),
                    List.of(CitationRule.of("market:limitup:"))),
            spec(
                    "eastmoney-news",
                    "东方财富",
                    "财经快讯",
                    "https://np-weblist.eastmoney.com/comm/web/getFastNewsList",
                    "不跨问题缓存",
                    "快讯，不跨问题缓存",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "与财联社、新闻联播一起在新闻问题里各请求一次。",
                    List.of("np-weblist.eastmoney.com", "getfastnewslist"),
                    List.of(CitationRule.of("news:em:"))),
            spec(
                    "tencent-kline",
                    "腾讯证券",
                    "指数日线、个股前复权日线、美股指数",
                    "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get",
                    "K 线面板优先走这里，同一只股票当天最多两次",
                    "日线，同一只股票当天最多刷新两次",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "gu.qq.com/robots.txt 为 Disallow: /，但日线请求打在 web.ifzq.gtimg.cn，该主机没有 robots 协议。",
                    List.of("ifzq.gtimg.cn"),
                    List.of(CitationRule.of("market:trend:"), CitationRule.of("sector:benchmark:"))),
            spec(
                    "ths-sector",
                    "同花顺",
                    "行业板块一览",
                    "http://q.10jqka.com.cn/thshy/index/field/199112/order/desc/page/",
                    "行业轮动结果缓存 10 分钟；大盘问题直接抓页面，最多 60 页",
                    "板块页；行业轮动缓存 10 分钟，大盘问题不缓存",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "解析 HTML 而不是要 cookie 的 ajax 接口。q.10jqka.com.cn/robots.txt 为 404。大盘每次提问都会重抓。",
                    List.of("q.10jqka.com.cn"),
                    List.of(CitationRule.of("market:sector:"), CitationRule.of("sector:ths:"))),
            spec(
                    "ths-board",
                    "同花顺",
                    "板块指数日线",
                    "https://d.10jqka.com.cn/v6/line/bk_",
                    "随行业轮动缓存 10 分钟；复盘另有 15 分钟缓存",
                    "板块日线，行业轮动缓存 10 分钟",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "每个板块一次请求，并发受全局 4 连接限制。",
                    List.of("d.10jqka.com.cn"),
                    List.of()),
            spec(
                    "ths-management",
                    "同花顺",
                    "管理层与持股",
                    "https://basic.10jqka.com.cn/mapp/{code}/a_manager_introduce.json",
                    "缓存约 7 天",
                    "管理层缓存约 7 天",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "按公司按需抓取。",
                    List.of("basic.10jqka.com.cn", "a_manager_introduce"),
                    List.of(CitationRule.of("management:"))),
            spec(
                    "cls-news",
                    "财联社",
                    "电报快讯",
                    "https://www.cls.cn/v1/roll/get_roll_list",
                    "不跨问题缓存，每次约 20 条",
                    "按电报发布时间，不跨问题缓存",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "请求带站内签名。www.cls.cn/robots.txt 只禁止校验文件和图片，没有 Crawl-delay。",
                    List.of("cls.cn"),
                    List.of(CitationRule.of("market:news:"), CitationRule.of("news:cls:"))),
            spec(
                    "legulegu-breadth",
                    "乐咕乐股",
                    "涨跌家数 / 市场宽度",
                    "https://legulegu.com/stockdata/market-activity",
                    "不跨问题缓存",
                    "以页面统计时刻为准，不跨问题缓存",
                    NEEDS_AGREEMENT,
                    true,
                    1000,
                    "2026-12-01 的 robots.txt 允许 /stockdata 首页，没有单独禁止 market-activity；"
                            + "Googlebot 段写了 Crawl-delay: 1。本项因此至少间隔 1 秒。",
                    List.of("legulegu.com"),
                    List.of(CitationRule.of("market:breadth:"))),
            spec(
                    "cctv-xinwen",
                    "央视网",
                    "新闻联播文字稿",
                    "https://tv.cctv.com/lm/xwlb/day/",
                    "不缓存。每次看今天和昨天，目录页之外再逐条抓正文",
                    "晚间播出，常需看前一日",
                    NEEDS_AGREEMENT,
                    true,
                    0,
                    "一条新闻一次请求，是新闻问题里请求次数最多的来源。tv.cctv.com/robots.txt 为 404。",
                    List.of("cctv.com"),
                    List.of(CitationRule.of("news:cctv:"))),
            spec(
                    "baidu-search",
                    "百度千帆",
                    "联网搜索（优先）",
                    "https://qianfan.baidubce.com/v2/ai_search/web_search",
                    "不缓存。未配置密钥或失败时改走 DeepSeek",
                    "检索时刻，网页原文可能更早",
                    UNKNOWN,
                    true,
                    0,
                    "官方 API，每日免费额度约 100 次。搜索结果能否公开展示未核对，按 unknown 登记。",
                    List.of("qianfan.baidubce.com"),
                    List.of()),
            spec(
                    "deepseek-search",
                    "DeepSeek",
                    "联网搜索（回落）",
                    "https://api.deepseek.com/v1/tools/search",
                    "不缓存。只在百度不可用时调用",
                    "检索时刻，网页原文可能更早",
                    UNKNOWN,
                    true,
                    0,
                    "只拦截搜索路径，不影响对话模型。结果能否公开展示未核对。",
                    List.of("api.deepseek.com/v1/tools/search"),
                    List.of()),
            spec(
                    "overseas-indices",
                    "腾讯证券 / 新浪财经",
                    "美股与港股指数",
                    "美股走腾讯 usfqkline，港股走新浪 hq.sinajs.cn",
                    "不跨问题缓存，取最近交易日",
                    "最近一个交易日收盘",
                    NEEDS_AGREEMENT,
                    false,
                    0,
                    "没有单独的开关：关闭 tencent-kline 会停美股，关闭 sina-quote 会停港股。",
                    List.of(),
                    List.of(CitationRule.of("news:overseas:"))),
            spec(
                    "web-search",
                    "网页搜索",
                    "搜索结果里的具体网页",
                    "百度千帆或 DeepSeek，见当次 data.provider",
                    "不缓存",
                    "检索时刻，网页原文可能更早",
                    UNKNOWN,
                    false,
                    0,
                    "关闭搜索要分别关 baidu-search 与 deepseek-search。角标上的站点名是结果页面，不是接口商。",
                    List.of(),
                    List.of(CitationRule.of("web:"))),
            spec(
                    "review-market",
                    "腾讯证券 / 东方财富 / 同花顺",
                    "复盘用的基准、个股与行业日线",
                    "基准走腾讯，个股走东财，行业走同花顺",
                    "复盘结果进程内缓存 15 分钟",
                    "日线，复盘缓存 15 分钟",
                    NEEDS_AGREEMENT,
                    false,
                    0,
                    "展示用汇总。真正发请求的是 tencent-kline、eastmoney-kline、ths-board。",
                    List.of(),
                    List.of(CitationRule.of("review:benchmark:"))),
            spec(
                    "internal-rules",
                    "本系统",
                    "市场状态分类",
                    "规则计算，不访问外部网站",
                    "随大盘结果一起生成",
                    "由行情规则计算，不是外部行情",
                    INTERNAL,
                    false,
                    0,
                    "不需要许可，也不能单独关闭。",
                    List.of(),
                    List.of(CitationRule.of("market:state:"))),
            spec(
                    "internal-memory",
                    "本系统",
                    "研究档案",
                    "本地 SQLite",
                    "写入即保存",
                    "研究档案，写在本系统",
                    INTERNAL,
                    false,
                    0,
                    "用户与助手写下的内容，不是第三方行情。",
                    List.of(),
                    List.of(CitationRule.of("memory:"))),
            spec(
                    "internal-judgment",
                    "本系统",
                    "每日判断存档",
                    "本地 daily_reports",
                    "按交易日覆盖保存",
                    "每日判断存档",
                    INTERNAL,
                    false,
                    0,
                    "与机构调研的 research:公司代码 不是同一类。",
                    List.of(),
                    List.of(CitationRule.when("research:", "date"))),
            spec(
                    "internal-review",
                    "本系统",
                    "复盘样本",
                    "本地每日判断",
                    "随复盘读取",
                    "复盘样本存档",
                    INTERNAL,
                    false,
                    0,
                    "样本本身是存档；后面的行情引用见 review-market。",
                    List.of(),
                    List.of(CitationRule.of("review:"))));

    private DataSourceCatalog() {}

    public static List<DataSourceSpec> all() {
        return ALL;
    }

    public static Optional<DataSourceSpec> find(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        for (DataSourceSpec spec : ALL) {
            if (spec.id().equals(id)) {
                return Optional.of(spec);
            }
        }
        return Optional.empty();
    }

    public static List<String> upstreamIds() {
        List<String> ids = new ArrayList<>();
        for (DataSourceSpec spec : ALL) {
            if (spec.upstream()) {
                ids.add(spec.id());
            }
        }
        return List.copyOf(ids);
    }

    /** 最长的 URL 标记命中者胜出，避免东财多个子域互相盖住。 */
    public static Optional<DataSourceSpec> matchUrl(String url) {
        if (url == null || url.isBlank()) {
            return Optional.empty();
        }
        String haystack = url.toLowerCase(Locale.ROOT);
        DataSourceSpec best = null;
        int bestLength = -1;
        for (DataSourceSpec spec : ALL) {
            if (!spec.upstream()) {
                continue;
            }
            for (String marker : spec.urlMarkers()) {
                if (marker.isEmpty() || !haystack.contains(marker.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                if (marker.length() > bestLength) {
                    best = spec;
                    bestLength = marker.length();
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /** 最长的引用前缀胜出；同长度时 {@code when} 必须匹配。 */
    public static Attribution attribution(String sourceId) {
        if (sourceId == null || sourceId.isBlank()) {
            return Attribution.NONE;
        }
        Attribution best = Attribution.NONE;
        int bestLength = -1;
        for (DataSourceSpec spec : ALL) {
            for (CitationRule rule : spec.citations()) {
                if (!matches(rule, sourceId) || rule.prefix().length() < bestLength) {
                    continue;
                }
                if (rule.prefix().length() == bestLength && best.known()) {
                    continue;
                }
                bestLength = rule.prefix().length();
                String delay = rule.delay() == null || rule.delay().isEmpty() ? spec.delay() : rule.delay();
                best = new Attribution(spec.id(), spec.name(), delay, spec.license());
            }
        }
        return best;
    }

    public static Map<String, Object> klineAttribution(String asOf) {
        DataSourceSpec primary = find("tencent-kline").orElseThrow();
        DataSourceSpec fallback = find("eastmoney-kline").orElseThrow();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("provider", primary.name());
        row.put("provider_id", primary.id());
        row.put("fallback", fallback.name());
        row.put("fallback_id", fallback.id());
        row.put("delay", primary.delay());
        row.put("as_of", asOf == null ? "" : asOf);
        return row;
    }

    /** 给页面的登记表。字段与文档一致，不含密钥。 */
    public static List<Map<String, Object>> pageCatalog() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (DataSourceSpec spec : ALL) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", spec.id());
            row.put("name", spec.name());
            row.put("data", spec.data());
            row.put("endpoint", spec.endpoint());
            row.put("refresh", spec.refresh());
            row.put("delay", spec.delay());
            row.put("license", spec.license());
            row.put("upstream", spec.upstream());
            row.put("min_interval_ms", spec.minIntervalMs());
            row.put("polite", spec.polite());
            List<Map<String, String>> rules = new ArrayList<>();
            for (CitationRule rule : spec.citations()) {
                Map<String, String> item = new LinkedHashMap<>();
                item.put("prefix", rule.prefix());
                item.put("when", rule.when() == null ? "" : rule.when());
                item.put(
                        "delay",
                        rule.delay() == null || rule.delay().isEmpty() ? spec.delay() : rule.delay());
                rules.add(item);
            }
            row.put("citations", rules);
            rows.add(row);
        }
        return List.copyOf(rows);
    }

    private static boolean matches(CitationRule rule, String id) {
        String prefix = rule.prefix();
        if (prefix == null || prefix.isEmpty() || !id.startsWith(prefix)) {
            return false;
        }
        String rest = id.substring(prefix.length());
        String when = rule.when() == null ? "" : rule.when();
        return switch (when) {
            case "" -> true;
            case "code" -> rest.length() >= 6 && digits(rest, 6) && (rest.length() == 6 || !digit(rest.charAt(6)));
            case "date" -> rest.length() >= 10 && rest.charAt(4) == '-' && rest.charAt(7) == '-';
            default -> false;
        };
    }

    private static boolean digits(String text, int count) {
        for (int i = 0; i < count; i++) {
            if (!digit(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean digit(char character) {
        return character >= '0' && character <= '9';
    }

    private static DataSourceSpec spec(
            String id,
            String name,
            String data,
            String endpoint,
            String refresh,
            String delay,
            String license,
            boolean upstream,
            int minIntervalMs,
            String polite,
            List<String> markers,
            List<CitationRule> citations) {
        return new DataSourceSpec(
                id,
                name,
                data,
                endpoint,
                refresh,
                delay,
                license,
                upstream,
                minIntervalMs,
                polite,
                markers,
                citations);
    }
}

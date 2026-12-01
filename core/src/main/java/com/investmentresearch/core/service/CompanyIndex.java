package com.investmentresearch.core.service;

import com.investmentresearch.core.domain.StockRef;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一次提问用的公司名索引。全表只在目录列表换实例时重建，匹配走 trie，不再对每只股票做 indexOf。
 *
 * <p>二字名称和二字别名必须落在边界上：前面不是汉字（或是「的 / 买」这类切分字），后面也不是汉字，
 * 除非后面接的是「的」「怎么样」这类问句尾巴。这样「平安」不会从「中国平安」「平安银行」「平安夜」里被截出来。
 * 三字及以上仍按子串匹配，但同一段文本只保留更长的命中。
 *
 * <p>代码和名称指向不同公司时，名称赢。裸代码只在文本里没有任何公司名时才用，多个代码取最先出现的那个。
 */
final class CompanyIndex {
    /** 常见简称，机械规则切不出来（招行、宁王）。目标公司不在目录里就跳过。 */
    private static final Map<String, String> CURATED =
            Map.ofEntries(
                    Map.entry("茅台", "贵州茅台"),
                    Map.entry("招行", "招商银行"),
                    Map.entry("工行", "工商银行"),
                    Map.entry("建行", "建设银行"),
                    Map.entry("农行", "农业银行"),
                    Map.entry("中行", "中国银行"),
                    Map.entry("交行", "交通银行"),
                    Map.entry("宁王", "宁德时代"),
                    Map.entry("浦发", "浦发银行"),
                    Map.entry("伊利", "伊利股份"),
                    Map.entry("美的", "美的集团"));

    /**
     * 二字别名里过于普通的词。全名仍可命中，「食品怎么样」不会落到「青岛食品」。
     * 目录里真有一只股票就叫这个二字名时不受影响。
     */
    private static final Set<String> STOPWORDS =
            Set.of(
                    "市场", "新闻", "政策", "策略", "情绪", "走势", "科技", "银行", "食品", "医药",
                    "环境", "环保", "电力", "石油", "建筑", "建材", "化工", "化学", "证券", "保险",
                    "集团", "股份", "控股", "发展", "电子", "能源", "汽车", "信息", "国际", "实业",
                    "材料", "生物", "健康", "医疗", "消费", "数据", "网络", "软件", "教育", "文化",
                    "黄金", "白银", "稀土", "高速", "水务", "水泥", "钢铁", "煤炭", "有色", "地产",
                    "房产", "金融", "资本", "投资", "商业", "农业", "工业", "交通", "建设", "传媒",
                    "家电", "白酒", "啤酒", "饮料", "游戏", "影视", "旅游", "酒店", "军工", "航空",
                    "港口", "光伏", "芯片", "锂电", "疫苗", "中药", "动力", "东方", "船舶", "药业",
                    "电信", "通信", "智能", "中国", "公用", "创业", "创新");

    private static final List<String> LISTING_PREFIXES = List.of("S*ST", "*ST", "ST", "PT");
    private static final List<String> MARKERS = List.of("-UW", "-WD", "-U", "-W");
    private static final List<String> CORPORATE_SUFFIXES = List.of("股份", "集团", "控股");

    /** 长的放前面，避免「黑龙江」被「黑」之类的短前缀截断。名单里没有单字。 */
    private static final List<String> REGIONS = regions();

    private static final Pattern SIX_DIGITS = Pattern.compile("(?<!\\d)(\\d{6})(?!\\d)");
    private static final String LEFT_BOUNDARY = "买看查比持有在把将从和与跟对想问的了吗呢吧啊呀";
    private static final List<String> RIGHT_SUFFIXES =
            List.of(
                    "怎么样", "怎样", "怎么", "如何", "市盈", "市净", "股价", "财报", "营收", "利润",
                    "估值", "公告", "基本面", "今年", "最近", "今天", "今日", "的", "了", "吗", "呢",
                    "吧", "啊", "呀", "和", "与", "跟", "比", "及", "或");

    private final Map<String, StockRef> byCode = new HashMap<>();
    private final Node root = new Node();

    static CompanyIndex build(List<StockRef> stocks) {
        CompanyIndex index = new CompanyIndex();
        List<StockRef> rows = stocks == null ? List.of() : stocks;
        Map<String, StockRef> byNormalized = new HashMap<>();
        for (StockRef stock : rows) {
            StockRef shown = shown(stock);
            if (shown == null) {
                continue;
            }
            index.byCode.putIfAbsent(shown.code(), shown);
            String normalized = normalize(stock.name());
            if (normalized.length() < 2) {
                continue;
            }
            byNormalized.putIfAbsent(normalized, shown);
            index.insert(normalized, shown);
        }

        Map<String, StockRef> aliasOwner = new HashMap<>();
        Set<String> ambiguous = new LinkedHashSet<>();
        for (StockRef stock : rows) {
            StockRef shown = byNormalized.get(normalize(stock.name()));
            if (shown == null) {
                continue;
            }
            for (String alias : mechanicalAliases(normalize(stock.name()))) {
                claim(aliasOwner, ambiguous, alias, shown);
            }
        }
        for (Map.Entry<String, String> curated : CURATED.entrySet()) {
            StockRef target = byNormalized.get(curated.getValue());
            if (target != null) {
                claim(aliasOwner, ambiguous, curated.getKey(), target);
            }
        }
        for (Map.Entry<String, StockRef> alias : aliasOwner.entrySet()) {
            String surface = alias.getKey();
            if (surface.length() == 2 && STOPWORDS.contains(surface)) {
                continue;
            }
            if (index.occupied(surface)) {
                continue;
            }
            index.insert(surface, alias.getValue());
        }
        return index;
    }

    /** 没有任何公司名时返回 null。调用方再决定是大盘、通用问答还是留在当前会话。 */
    StockRef find(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        List<Hit> names = namesIn(text);
        if (!names.isEmpty()) {
            Hit best = names.get(0);
            for (Hit hit : names) {
                if (hit.start < best.start) {
                    best = hit;
                }
            }
            return best.stock;
        }
        Hit code = earliestCode(text);
        return code == null ? null : code.stock;
    }

    private List<Hit> namesIn(String text) {
        List<Hit> hits = new ArrayList<>();
        for (int start = 0; start < text.length(); start++) {
            Node node = root;
            for (int end = start; end < text.length(); end++) {
                node = node.next.get(text.charAt(end));
                if (node == null) {
                    break;
                }
                if (node.stock == null) {
                    continue;
                }
                int exclusive = end + 1;
                int length = exclusive - start;
                if (length == 2 && !bounded(text, start, exclusive)) {
                    continue;
                }
                hits.add(new Hit(node.stock, start, exclusive));
            }
        }
        hits.sort(
                Comparator.comparingInt((Hit hit) -> hit.end - hit.start)
                        .reversed()
                        .thenComparingInt(hit -> hit.start));
        List<Hit> kept = new ArrayList<>();
        for (Hit hit : hits) {
            boolean overlaps = false;
            for (Hit taken : kept) {
                if (hit.start < taken.end && taken.start < hit.end) {
                    overlaps = true;
                    break;
                }
            }
            if (!overlaps) {
                kept.add(hit);
            }
        }
        return kept;
    }

    private Hit earliestCode(String text) {
        Matcher matcher = SIX_DIGITS.matcher(text);
        Hit best = null;
        while (matcher.find()) {
            StockRef stock = byCode.get(matcher.group(1));
            if (stock == null) {
                continue;
            }
            if (best == null || matcher.start(1) < best.start) {
                best = new Hit(stock, matcher.start(1), matcher.end(1));
            }
        }
        return best;
    }

    private void insert(String surface, StockRef stock) {
        Node node = root;
        for (int i = 0; i < surface.length(); i++) {
            node = node.child(surface.charAt(i));
        }
        if (node.stock == null) {
            node.stock = stock;
        }
    }

    private boolean occupied(String surface) {
        Node node = root;
        for (int i = 0; i < surface.length(); i++) {
            node = node.next.get(surface.charAt(i));
            if (node == null) {
                return false;
            }
        }
        return node.stock != null;
    }

    private static void claim(
            Map<String, StockRef> owner, Set<String> ambiguous, String alias, StockRef stock) {
        if (alias.length() < 2 || ambiguous.contains(alias)) {
            return;
        }
        StockRef existing = owner.get(alias);
        if (existing == null) {
            owner.put(alias, stock);
        } else if (!existing.code().equals(stock.code())) {
            owner.remove(alias);
            ambiguous.add(alias);
        }
    }

    private static List<String> mechanicalAliases(String normalized) {
        if (normalized.length() < 2) {
            return List.of();
        }
        String core = stripMarker(stripListingPrefix(normalized));
        LinkedHashSet<String> aliases = new LinkedHashSet<>();
        if (!core.equals(normalized)) {
            aliases.add(core);
        }
        String withoutSuffix = stripCorporateSuffix(core);
        if (withoutSuffix != null) {
            aliases.add(withoutSuffix);
        }
        String withoutRegion = stripRegion(core);
        if (withoutRegion != null) {
            aliases.add(withoutRegion);
        }
        aliases.remove(normalized);
        aliases.removeIf(alias -> alias.length() < 2);
        return List.copyOf(aliases);
    }

    private static String stripListingPrefix(String name) {
        for (String prefix : LISTING_PREFIXES) {
            if (name.startsWith(prefix) && name.length() > prefix.length()) {
                return name.substring(prefix.length());
            }
        }
        return name;
    }

    private static String stripMarker(String name) {
        String value = name;
        for (String marker : MARKERS) {
            if (value.endsWith(marker) && value.length() > marker.length()) {
                value = value.substring(0, value.length() - marker.length());
                break;
            }
        }
        if (value.length() >= 2) {
            char last = value.charAt(value.length() - 1);
            char previous = value.charAt(value.length() - 2);
            if ((last == 'A' || last == 'B' || last == 'Ａ' || last == 'Ｂ') && isCjk(previous)) {
                value = value.substring(0, value.length() - 1);
            }
        }
        return value;
    }

    private static String stripCorporateSuffix(String name) {
        for (String suffix : CORPORATE_SUFFIXES) {
            if (name.endsWith(suffix) && name.length() - suffix.length() >= 2) {
                return name.substring(0, name.length() - suffix.length());
            }
        }
        return null;
    }

    private static String stripRegion(String name) {
        for (String region : REGIONS) {
            if (name.startsWith(region) && name.length() - region.length() >= 2) {
                return name.substring(region.length());
            }
        }
        return null;
    }

    /** 二字命中：左边要断开，右边要么断开，要么是问句尾巴。 */
    static boolean bounded(String text, int start, int end) {
        if (start > 0) {
            char previous = text.charAt(start - 1);
            if (isCjk(previous) && LEFT_BOUNDARY.indexOf(previous) < 0) {
                return false;
            }
        }
        if (end >= text.length()) {
            return true;
        }
        char next = text.charAt(end);
        if (!isCjk(next)) {
            return true;
        }
        String rest = text.substring(end);
        for (String suffix : RIGHT_SUFFIXES) {
            if (rest.startsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCjk(char value) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(value);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS;
    }

    static String normalize(String name) {
        if (name == null || name.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            if (!Character.isWhitespace(name.charAt(i))) {
                out.append(name.charAt(i));
            }
        }
        return out.toString();
    }

    private static StockRef shown(StockRef stock) {
        if (stock == null || stock.code() == null || stock.code().isBlank()) {
            return null;
        }
        String normalized = normalize(stock.name());
        if (normalized.isEmpty()) {
            return new StockRef(stock.code(), stock.code());
        }
        String raw = stock.name().strip();
        String display = raw.equals(normalized) ? raw : normalized;
        return new StockRef(stock.code(), display);
    }

    private static List<String> regions() {
        List<String> regions =
                new ArrayList<>(
                        List.of(
                                "内蒙古", "黑龙江", "贵州", "四川", "江苏", "浙江", "上海", "北京", "中国",
                                "山东", "广东", "湖南", "湖北", "安徽", "福建", "重庆", "南京", "宁波",
                                "厦门", "青岛", "苏州", "深圳", "广州", "杭州", "成都", "武汉", "西安",
                                "天津", "大连", "沈阳", "长春", "济南", "郑州", "长沙", "合肥", "福州",
                                "南昌", "昆明", "贵阳", "兰州", "海口", "南宁", "太原", "吉林", "河北",
                                "河南", "山西", "江西", "云南", "广西", "甘肃", "海南", "宁夏", "新疆",
                                "西藏", "青海"));
        regions.sort(Comparator.comparingInt(String::length).reversed());
        return List.copyOf(regions);
    }

    private static final class Node {
        private final Map<Character, Node> next = new HashMap<>();
        private StockRef stock;

        private Node child(char value) {
            Node child = next.get(value);
            if (child == null) {
                child = new Node();
                next.put(value, child);
            }
            return child;
        }
    }

    private record Hit(StockRef stock, int start, int end) {}
}

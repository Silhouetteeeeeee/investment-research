package com.investmentresearch.core.service;

import com.investmentresearch.core.domain.StockRef;
import com.investmentresearch.core.port.CompanyDirectory;
import java.util.List;
import java.util.Objects;

/**
 * 公司、大盘、通用问答三条路。
 *
 * <p>点名公司（代码、全名或别名）优先。名称和另一家的裸代码冲突时用名称，避免句子里先出现的六位数字抢走后面的公司。
 * 然后才是大盘：「市场 / 新闻 / 政策 / 策略 / 情绪 / 走势」不再单独算大盘，除非同时在问当下（今天、怎么样、有什么）。
 * 概念问法（什么是、怎么算、有什么区别）即使带这些词也不是大盘。
 *
 * <p>没有公司、也没有当前会话时，概念问题走 {@link #GENERAL_CODE}，交给模型直接回答。
 * 既不是公司也不是概念的新问题仍然没有 code，由 AskService 提示补上公司名。
 */
public final class QuestionRouter {
    public static final String MARKET_CODE = "MARKET";
    public static final String MARKET_NAME = "大盘";
    public static final String GENERAL_CODE = "GENERAL";
    public static final String GENERAL_NAME = "问答";

    /** 单独出现就足够判定为大盘或交易流程。过宽的二字词见 {@link #WEAK_MARKET_WORDS}。 */
    private static final List<String> STRONG_MARKET_WORDS =
            List.of(
                    "大盘", "指数", "上证", "深证", "创业板", "科创", "沪深300", "中证",
                    "两市", "A股", "a股", "行情", "板块", "涨停", "跌停",
                    "成交量", "成交额", "仓位", "操作建议", "北向", "轮动", "题材",
                    "热点", "后市", "减仓", "加仓", "轻仓", "重仓", "空仓", "满仓",
                    "怎么走", "事件", "海外", "美股",
                    "港股", "美联储", "降息", "降准", "关税", "消息面", "利好", "利空",
                    "影响哪些行业", "行业轮动", "强势行业", "板块强弱", "主线",
                    "哪些行业", "什么行业", "走强", "走弱", "热点能否持续",
                    "选股", "筛选", "候选股", "股票池", "值得研究", "值得关注",
                    "复盘", "命中", "超额", "准不准", "几成仓", "建仓", "持仓",
                    "止损", "止盈", "失误", "观察窗口", "存档",
                    "记录今天", "记录一下今天", "保存今天", "保存一下今天",
                    "记下来", "存下来");

    /** 这些词会嵌进概念问句（什么是市场风险、新闻是什么意思），不能再单独翻成大盘。 */
    private static final List<String> WEAK_MARKET_WORDS =
            List.of("市场", "新闻", "政策", "策略", "情绪", "走势");

    private static final List<String> TIME_WORDS =
            List.of("今天", "今日", "最近", "最新", "当前", "现在", "盘中", "本周", "这周", "昨日", "昨天");

    private static final List<String> STATUS_CUES =
            List.of("怎么样", "怎么看", "如何", "分析", "解读", "影响", "有哪些", "有什么");

    private static final List<String> KNOWLEDGE_CUES =
            List.of(
                    "什么是", "是什么", "何为", "何谓", "什么意思", "啥意思",
                    "如何理解", "怎么理解", "怎样理解",
                    "怎么算", "如何计算", "怎样计算", "计算公式",
                    "解释一下", "解释下",
                    "的定义", "定义是", "的含义", "含义是",
                    "有什么区别", "有何区别", "的区别",
                    "的原理", "原理是",
                    "为什么");

    private static final List<String> ANAPHORA_WORDS = List.of("它", "该股", "这家", "该公司", "这只", "此股");

    private final CompanyDirectory directory;
    private volatile Snapshot snapshot;

    public QuestionRouter(CompanyDirectory directory) {
        this.directory = directory;
    }

    /** 六位代码才算股票代码；MARKET / GENERAL 不绑默认公司，避免工具把它们当公司名去解析。 */
    public static boolean bindsCompany(String code) {
        return code != null
                && !code.isEmpty()
                && !MARKET_CODE.equals(code)
                && !GENERAL_CODE.equals(code);
    }

    public Route route(String currentCode, String currentName, String question) {
        StockRef mentioned = findCompanyInText(question);
        if (mentioned != null) {
            String name = mentioned.name() == null || mentioned.name().isEmpty()
                    ? mentioned.code()
                    : mentioned.name();
            return new Route(mentioned.code(), name, !Objects.equals(mentioned.code(), currentCode));
        }
        if (isMarketQuestion(question) && !(bindsCompany(currentCode) && refersToCompany(question))) {
            return new Route(MARKET_CODE, MARKET_NAME, !MARKET_CODE.equals(currentCode));
        }
        if ((currentCode == null || currentCode.isEmpty()) && isKnowledgeQuestion(question)) {
            return new Route(GENERAL_CODE, GENERAL_NAME, true);
        }
        return new Route(currentCode, currentName, false);
    }

    StockRef findCompanyInText(String text) {
        String value = text == null ? "" : text.strip();
        if (value.isEmpty()) {
            return null;
        }
        return index().find(value);
    }

    /**
     * 目录每次都问一句 {@code all()}，但适配器返回的是同一份缓存列表时，这里的 trie 不重建。
     * 列表换了实例（主表刷新）才重建，所以改名后的下一次提问能看见新名字。
     */
    private CompanyIndex index() {
        List<StockRef> stocks = directory.all();
        if (stocks == null) {
            stocks = List.of();
        }
        Snapshot current = snapshot;
        if (current != null && current.stocks == stocks) {
            return current.index;
        }
        synchronized (this) {
            current = snapshot;
            if (current != null && current.stocks == stocks) {
                return current.index;
            }
            Snapshot built = new Snapshot(stocks, CompanyIndex.build(stocks));
            snapshot = built;
            return built.index;
        }
    }

    static boolean refersToCompany(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return containsAny(text, ANAPHORA_WORDS);
    }

    static boolean isMarketQuestion(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        // 概念问法优先于大盘词，但「今天为什么大盘跌了」这种带时间的仍是大盘
        if (isKnowledgeQuestion(text) && !containsAny(text, TIME_WORDS)) {
            return false;
        }
        if (containsAny(text, STRONG_MARKET_WORDS)) {
            return true;
        }
        return containsAny(text, WEAK_MARKET_WORDS)
                && (containsAny(text, TIME_WORDS) || containsAny(text, STATUS_CUES));
    }

    static boolean isKnowledgeQuestion(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return containsAny(text, KNOWLEDGE_CUES);
    }

    private static boolean containsAny(String text, List<String> words) {
        for (String word : words) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private record Snapshot(List<StockRef> stocks, CompanyIndex index) {}
}

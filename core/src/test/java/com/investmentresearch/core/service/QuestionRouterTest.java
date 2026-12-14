package com.investmentresearch.core.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.investmentresearch.core.domain.StockRef;
import com.investmentresearch.core.port.CompanyDirectory;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class QuestionRouterTest {

    private static final List<StockRef> STOCKS =
            List.of(
                    new StockRef("605499", "东鹏饮料"),
                    new StockRef("600519", "贵州茅台"),
                    new StockRef("601318", "中国平安"),
                    new StockRef("000001", "平安银行"),
                    new StockRef("000002", "平安"),
                    new StockRef("600000", " "),
                    new StockRef("600001", " 浦发银行 "),
                    new StockRef("000858", "五 粮 液"),
                    new StockRef("003012", "东鹏控股"),
                    new StockRef("001219", "青岛食品"),
                    new StockRef("600036", "招商银行"),
                    new StockRef("601398", "工商银行"),
                    new StockRef("600887", "伊利股份"));

    private final QuestionRouter router = new QuestionRouter(new FakeDirectory(STOCKS));

    @Test
    void company_name_beats_a_code_of_a_different_company() {
        // 名称优先于另一家的裸代码，不管代码出现在前面还是后面
        assertThat(router.route(null, null, "贵州茅台和605499哪个好").code()).isEqualTo("600519");
        assertThat(router.route(null, null, "605499和贵州茅台哪个好").code()).isEqualTo("600519");
        // 只有代码时仍然认代码
        Route onlyCode = router.route(null, null, "605499怎么样");
        assertThat(onlyCode.code()).isEqualTo("605499");
        assertThat(onlyCode.name()).isEqualTo("东鹏饮料");
    }

    @Test
    void six_digit_code_not_in_the_directory_is_ignored() {
        assertThat(router.route(null, null, "订单123456怎么办").code()).isNull();
        // 七位数字不算六位代码
        assertThat(router.route(null, null, "订单1234567怎么办").code()).isNull();
    }

    @Test
    void unknown_code_falls_through_to_name_match() {
        Route route = router.route(null, null, "123456 贵州茅台");

        assertThat(route.code()).isEqualTo("600519");
        assertThat(route.name()).isEqualTo("贵州茅台");
    }

    @Test
    void earliest_name_wins_and_longer_name_breaks_the_tie() {
        // 「平安银行」与「平安」都从 0 开始，名字更长者胜
        assertThat(router.route(null, null, "平安银行怎么样").name()).isEqualTo("平安银行");
        // 先出现者胜：贵州茅台在 0，中国平安在 5
        assertThat(router.route(null, null, "贵州茅台和中国平安").name()).isEqualTo("贵州茅台");
    }

    @Test
    void matched_name_is_the_stripped_name_from_the_directory() {
        Route route = router.route(null, null, "浦发银行怎么样");

        assertThat(route.code()).isEqualTo("600001");
        assertThat(route.name()).isEqualTo("浦发银行");
    }

    @Test
    void company_mentioned_in_text_beats_market_words() {
        Route route = router.route(null, null, "贵州茅台在A股大盘里怎么样");

        assertThat(route.code()).isEqualTo("600519");
        assertThat(route.reset()).isTrue();
    }

    @Test
    void market_question_without_current_company_resets_to_market() {
        Route route = router.route(null, null, "大盘怎么样");

        assertThat(route.code()).isEqualTo(QuestionRouter.MARKET_CODE);
        assertThat(route.name()).isEqualTo(QuestionRouter.MARKET_NAME);
        assertThat(route.reset()).isTrue();
    }

    @Test
    void market_question_keeps_current_company_when_it_uses_anaphora() {
        Route route = router.route("600519", "贵州茅台", "它的走势怎么样");

        assertThat(route.code()).isEqualTo("600519");
        assertThat(route.name()).isEqualTo("贵州茅台");
        assertThat(route.reset()).isFalse();
    }

    @Test
    void market_question_switches_away_when_it_does_not_refer_back() {
        Route route = router.route("600519", "贵州茅台", "大盘走势怎么样");

        assertThat(route.code()).isEqualTo(QuestionRouter.MARKET_CODE);
        assertThat(route.reset()).isTrue();
    }

    @Test
    void market_conversation_does_not_reset_again() {
        Route route = router.route(QuestionRouter.MARKET_CODE, QuestionRouter.MARKET_NAME, "大盘怎么样");

        assertThat(route.code()).isEqualTo(QuestionRouter.MARKET_CODE);
        assertThat(route.reset()).isFalse();
    }

    @Test
    void plain_question_keeps_the_current_company() {
        Route route = router.route("600519", "贵州茅台", "营收怎么样");

        assertThat(route.code()).isEqualTo("600519");
        assertThat(route.name()).isEqualTo("贵州茅台");
        assertThat(route.reset()).isFalse();
    }

    @Test
    void knowledge_question_keeps_the_current_company() {
        Route route = router.route("600519", "贵州茅台", "什么是市盈率");

        assertThat(route.code()).isEqualTo("600519");
        assertThat(route.reset()).isFalse();
    }

    @Test
    void knowledge_question_without_a_company_opens_general_qa() {
        Route route = router.route(null, null, "什么是市盈率");

        assertThat(route.code()).isEqualTo(QuestionRouter.GENERAL_CODE);
        assertThat(route.name()).isEqualTo(QuestionRouter.GENERAL_NAME);
        assertThat(route.reset()).isTrue();
    }

    @Test
    void general_session_does_not_reset_again() {
        Route route =
                router.route(QuestionRouter.GENERAL_CODE, QuestionRouter.GENERAL_NAME, "市盈率怎么算");

        assertThat(route.code()).isEqualTo(QuestionRouter.GENERAL_CODE);
        assertThat(route.reset()).isFalse();
    }

    @Test
    void bare_ping_an_alias_resolves_to_china_ping_an_when_no_shorter_stock_exists() {
        QuestionRouter aliasRouter =
                new QuestionRouter(
                        new FakeDirectory(
                                List.of(
                                        new StockRef("601318", "中国平安"),
                                        new StockRef("000001", "平安银行"))));

        assertThat(aliasRouter.route(null, null, "平安怎么样").code()).isEqualTo("601318");
        assertThat(aliasRouter.route(null, null, "平安怎么样").name()).isEqualTo("中国平安");
        // 二字别名不能从更长的公司名里截出来
        assertThat(aliasRouter.route(null, null, "平安银行怎么样").code()).isEqualTo("000001");
        assertThat(aliasRouter.route(null, null, "中国平安怎么样").code()).isEqualTo("601318");
    }

    @Test
    void name_index_follows_a_replaced_directory_list() {
        MutableDirectory directory =
                new MutableDirectory(List.of(new StockRef("600519", "贵州茅台")));
        QuestionRouter refreshing = new QuestionRouter(directory);

        assertThat(refreshing.route(null, null, "东鹏饮料怎么样").code()).isNull();

        directory.stocks = List.of(new StockRef("600519", "贵州茅台"), new StockRef("605499", "东鹏饮料"));

        assertThat(refreshing.route(null, null, "东鹏饮料怎么样").code()).isEqualTo("605499");
        assertThat(refreshing.route(null, null, "茅台怎么样").name()).isEqualTo("贵州茅台");
    }

    @ParameterizedTest(name = "[{index}] {0} → {1}")
    @MethodSource("routingCases")
    void routes_questions(String question, String code, String name, boolean reset) {
        Route route = router.route(null, null, question);

        assertThat(route.code()).isEqualTo(code);
        assertThat(route.name()).isEqualTo(name);
        assertThat(route.reset()).isEqualTo(reset);
    }

    static Stream<Arguments> routingCases() {
        return Stream.of(
                // 概念问题：没有公司也交给模型，弱大盘词不能把它们拐走
                row("什么是市盈率", QuestionRouter.GENERAL_CODE, QuestionRouter.GENERAL_NAME, true),
                row("市盈率怎么算", QuestionRouter.GENERAL_CODE, QuestionRouter.GENERAL_NAME, true),
                row("PE和PB有什么区别", QuestionRouter.GENERAL_CODE, QuestionRouter.GENERAL_NAME, true),
                row("市盈率的定义", QuestionRouter.GENERAL_CODE, QuestionRouter.GENERAL_NAME, true),
                row("为什么市盈率会失真", QuestionRouter.GENERAL_CODE, QuestionRouter.GENERAL_NAME, true),
                row("什么是市场风险", QuestionRouter.GENERAL_CODE, QuestionRouter.GENERAL_NAME, true),
                row("新闻是什么意思", QuestionRouter.GENERAL_CODE, QuestionRouter.GENERAL_NAME, true),
                row("什么是投资策略", QuestionRouter.GENERAL_CODE, QuestionRouter.GENERAL_NAME, true),
                row("情绪和走势是什么意思", QuestionRouter.GENERAL_CODE, QuestionRouter.GENERAL_NAME, true),
                row("为什么看大盘", QuestionRouter.GENERAL_CODE, QuestionRouter.GENERAL_NAME, true),
                // 带时间的大盘问法仍然是大盘；弱词要搭配「今天 / 怎么样 / 有什么」
                row("大盘怎么样", QuestionRouter.MARKET_CODE, QuestionRouter.MARKET_NAME, true),
                row("今天市场怎么样", QuestionRouter.MARKET_CODE, QuestionRouter.MARKET_NAME, true),
                row("有什么新闻", QuestionRouter.MARKET_CODE, QuestionRouter.MARKET_NAME, true),
                row("最新政策对白酒有什么影响", QuestionRouter.MARKET_CODE, QuestionRouter.MARKET_NAME, true),
                row("大盘走势怎么样", QuestionRouter.MARKET_CODE, QuestionRouter.MARKET_NAME, true),
                row("今天为什么大盘跌了", QuestionRouter.MARKET_CODE, QuestionRouter.MARKET_NAME, true),
                row("这个策略怎么样", QuestionRouter.MARKET_CODE, QuestionRouter.MARKET_NAME, true),
                row("北向资金今天怎么样", QuestionRouter.MARKET_CODE, QuestionRouter.MARKET_NAME, true),
                row("帮我选股", QuestionRouter.MARKET_CODE, QuestionRouter.MARKET_NAME, true),
                // 公司：全名、别名、空格名、代码
                row("贵州茅台怎么样", "600519", "贵州茅台", true),
                row("茅台的市盈率", "600519", "贵州茅台", true),
                row("买茅台", "600519", "贵州茅台", true),
                row("贵州茅台的市盈率是什么", "600519", "贵州茅台", true),
                row("605499怎么样", "605499", "东鹏饮料", true),
                row("贵州茅台和605499哪个好", "600519", "贵州茅台", true),
                row("605499和贵州茅台哪个好", "600519", "贵州茅台", true),
                row("600519和000001哪个好", "600519", "贵州茅台", true),
                row("123456和600519", "600519", "贵州茅台", true),
                row("600519贵州茅台怎么样", "600519", "贵州茅台", true),
                row("平安银行怎么样", "000001", "平安银行", true),
                row("中国平安怎么样", "601318", "中国平安", true),
                row("平安怎么样", "000002", "平安", true),
                row("买平安", "000002", "平安", true),
                row("贵州茅台和中国平安", "600519", "贵州茅台", true),
                row("浦发银行怎么样", "600001", "浦发银行", true),
                row("浦发怎么样", "600001", "浦发银行", true),
                row("五粮液怎么样", "000858", "五粮液", true),
                row("工行的市盈率", "601398", "工商银行", true),
                row("招行怎么样", "600036", "招商银行", true),
                row("伊利的营收", "600887", "伊利股份", true),
                row("东鹏饮料怎么样", "605499", "东鹏饮料", true),
                row("东鹏怎么样", "003012", "东鹏控股", true),
                row("青岛食品怎么样", "001219", "青岛食品", true),
                row("东鹏饮料在A股大盘里怎么样", "605499", "东鹏饮料", true),
                // 二字边界：嵌在更长的词里、或泛词别名，都不认
                row("茅台镇的酒怎么样", null, null, false),
                row("平平安安", null, null, false),
                row("平安夜怎么过", null, null, false),
                row("食品怎么样", null, null, false),
                row("订单123456怎么办", null, null, false),
                row("帮我看看这个", null, null, false),
                row("你好", null, null, false));
    }

    private static Arguments row(String question, String code, String name, boolean reset) {
        return Arguments.of(question, code, name, reset);
    }

    private static final class FakeDirectory implements CompanyDirectory {
        private final List<StockRef> stocks;

        FakeDirectory(List<StockRef> stocks) {
            this.stocks = stocks;
        }

        @Override
        public Optional<StockRef> byCode(String code) {
            return stocks.stream().filter(stock -> stock.code().equals(code)).findFirst();
        }

        @Override
        public Optional<StockRef> byName(String name) {
            return stocks.stream().filter(stock -> stock.name().equals(name)).findFirst();
        }

        @Override
        public List<StockRef> all() {
            return stocks;
        }
    }

    private static final class MutableDirectory implements CompanyDirectory {
        private List<StockRef> stocks;

        private MutableDirectory(List<StockRef> stocks) {
            this.stocks = stocks;
        }

        @Override
        public Optional<StockRef> byCode(String code) {
            return stocks.stream().filter(stock -> stock.code().equals(code)).findFirst();
        }

        @Override
        public Optional<StockRef> byName(String name) {
            return stocks.stream().filter(stock -> stock.name().equals(name)).findFirst();
        }

        @Override
        public List<StockRef> all() {
            return stocks;
        }
    }
}

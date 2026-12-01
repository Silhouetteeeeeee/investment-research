package com.investmentresearch.core.compliance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PublicNoticeTest {

    @Test
    void append_adds_the_notice_once_and_keeps_an_empty_answer() {
        assertThat(PublicNotice.append(null, PublicNotice.RESEARCH)).isEqualTo(PublicNotice.RESEARCH);
        assertThat(PublicNotice.append("  ", PublicNotice.RESEARCH)).isEqualTo(PublicNotice.RESEARCH);
        assertThat(PublicNotice.append("事实。", PublicNotice.RESEARCH))
                .isEqualTo("事实。\n\n" + PublicNotice.RESEARCH);
        assertThat(PublicNotice.append("事实。\n\n" + PublicNotice.RESEARCH, PublicNotice.RESEARCH))
                .isEqualTo("事实。\n\n" + PublicNotice.RESEARCH);
    }

    @Test
    void stream_suffix_closes_a_partial_answer_and_skips_a_finished_one() {
        String full = PublicNotice.append("事实。", PublicNotice.RESEARCH);
        assertThat(PublicNotice.streamSuffix("", full, PublicNotice.RESEARCH)).isEqualTo(full);
        assertThat(PublicNotice.streamSuffix("事实。", full, PublicNotice.RESEARCH))
                .isEqualTo("\n\n" + PublicNotice.RESEARCH);
        assertThat(PublicNotice.streamSuffix(full, full, PublicNotice.RESEARCH)).isEmpty();
        assertThat(PublicNotice.streamSuffix("草稿和最终正文不一致", full, PublicNotice.RESEARCH))
                .isEqualTo("\n\n" + PublicNotice.RESEARCH);
    }

    @Test
    void system_prompt_refuses_position_timing_and_price_targets() throws Exception {
        String prompt = resource("/prompts/system.md");
        assertThat(prompt).doesNotContain("可以给情景式的仓位与节奏建议");
        assertThat(prompt).contains("不给仓位、节奏、进出场时点");
        assertThat(prompt).contains("不要输出每股价值、目标价、合理价或买入价");
        assertThat(prompt).contains("不提供操作建议");
        assertThat(prompt).contains("信息整理助手，不是证券投资顾问");
    }

    @Test
    void trading_prompt_says_simulated_results_are_not_advice() throws Exception {
        String prompt = resource("/prompts/trading.md");
        assertThat(prompt).contains("不是给读者的投资建议");
        assertThat(prompt).contains("不要把模拟盈亏写成可复制的实盘收益");
        assertThat(prompt).contains("模拟成交没有滑点，费用也不完整");
    }

    private static String resource(String name) throws Exception {
        try (InputStream in = PublicNoticeTest.class.getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}

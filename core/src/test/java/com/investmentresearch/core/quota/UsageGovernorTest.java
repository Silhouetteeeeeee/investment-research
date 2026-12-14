package com.investmentresearch.core.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class UsageGovernorTest {
    private static final Instant MORNING = Instant.parse("2026-12-01T02:00:00Z");

    @Test
    void question_over_the_char_limit_is_rejected_without_taking_a_slot() {
        UsageGovernor governor = governor(limits(2, 1, 0, 0, 0, 0, 0), clock(MORNING));

        assertThatThrownBy(() -> governor.admit("user-a", "一二三"))
                .isInstanceOf(QuotaExceeded.class)
                .hasMessage(UsageGovernor.questionTooLong(2));
        // 超长不占名额，缩短后还能问；按码点而不是 UTF-16 单元计数
        assertThatCode(() -> governor.admit("user-a", "😀😀").close()).doesNotThrowAnyException();
    }

    @Test
    void per_caller_inflight_and_global_cap_are_independent() {
        UsageGovernor governor = governor(limits(0, 1, 0, 0, 1, 0, 0), clock(MORNING));

        UsageGovernor.Admission first = governor.admit("user-a", "东鹏");
        assertThatThrownBy(() -> governor.admit("user-a", "再问"))
                .isInstanceOf(QuotaExceeded.class)
                .hasMessage(UsageGovernor.CALLER_BUSY);

        assertThatThrownBy(() -> governor.admit("user-b", "茅台"))
                .isInstanceOf(QuotaExceeded.class)
                .hasMessage(UsageGovernor.GLOBAL_BUSY);

        first.close();
        UsageGovernor.Admission second = governor.admit("user-b", "茅台");
        second.close();
        second.close();
        assertThatCode(() -> governor.admit("user-b", "茅台再问").close()).doesNotThrowAnyException();
    }

    @Test
    void per_minute_window_slides_and_callers_do_not_share_it() {
        MutableClock clock = clock(MORNING);
        UsageGovernor governor = governor(limits(0, 0, 2, 0, 0, 0, 0), clock);

        governor.admit("user-a", "一").close();
        governor.admit("user-a", "二").close();
        assertThatThrownBy(() -> governor.admit("user-a", "三"))
                .isInstanceOf(QuotaExceeded.class)
                .hasMessage(UsageGovernor.TOO_FAST);
        // 另一个调用方有自己的窗口。空白键并进 anonymous，避免将来漏传身份时各算各的。
        assertThatCode(() -> governor.admit("user-b", "一").close()).doesNotThrowAnyException();
        governor.admit(null, "空").close();
        governor.admit("  ", "空二").close();
        assertThatThrownBy(() -> governor.admit(UsageGovernor.ANONYMOUS, "空三"))
                .isInstanceOf(QuotaExceeded.class)
                .hasMessage(UsageGovernor.TOO_FAST);

        clock.advance(Duration.ofSeconds(61));
        assertThatCode(() -> governor.admit("user-a", "四").close()).doesNotThrowAnyException();
    }

    @Test
    void daily_ask_cap_resets_at_shanghai_midnight() {
        MutableClock clock = clock(Instant.parse("2026-12-01T15:59:00Z"));
        UsageGovernor governor = governor(limits(0, 0, 0, 1, 0, 0, 0), clock);

        governor.admit("user-a", "今天").close();
        assertThatThrownBy(() -> governor.admit("user-a", "再来"))
                .isInstanceOf(QuotaExceeded.class)
                .hasMessage(UsageGovernor.DAILY_ASKS);
        assertThatCode(() -> governor.admit("user-b", "别人").close()).doesNotThrowAnyException();

        clock.advance(Duration.ofMinutes(2));
        assertThatCode(() -> governor.admit("user-a", "明天").close()).doesNotThrowAnyException();
    }

    @Test
    void model_token_budget_is_global_and_blocks_the_next_admit() {
        MutableClock clock = clock(MORNING);
        UsageGovernor governor = governor(limits(0, 0, 0, 0, 0, 100, 0), clock);

        assertThat(governor.modelBudgetExhausted()).isFalse();
        governor.recordModelTokens(40);
        governor.admit("user-a", "还够").close();
        // 正在进行的这一轮可以把额度打穿，下一轮才拒绝
        governor.recordModelTokens(70);
        assertThat(governor.modelBudgetExhausted()).isTrue();
        assertThatThrownBy(() -> governor.admit("user-b", "别人也不行"))
                .isInstanceOf(QuotaExceeded.class)
                .hasMessage(UsageGovernor.MODEL_BUDGET);

        clock.advance(Duration.ofHours(16));
        assertThat(governor.modelBudgetExhausted()).isFalse();
        assertThatCode(() -> governor.admit("user-b", "第二天").close()).doesNotThrowAnyException();
    }

    @Test
    void web_search_budget_stops_without_counting_the_refused_call() {
        MutableClock clock = clock(MORNING);
        UsageGovernor governor = governor(limits(0, 0, 0, 0, 0, 0, 1), clock);

        assertThat(governor.tryConsumeWebSearch()).isTrue();
        assertThat(governor.tryConsumeWebSearch()).isFalse();
        assertThat(governor.tryConsumeWebSearch()).isFalse();

        clock.advance(Duration.ofDays(1));
        assertThat(governor.tryConsumeWebSearch()).isTrue();
    }

    @Test
    void non_positive_limits_are_unlimited() {
        UsageGovernor governor = governor(QuotaLimits.unlimited(), clock(MORNING));

        for (int i = 0; i < 5; i++) {
            governor.admit("user-a", "x".repeat(8_000)).close();
        }
        governor.recordModelTokens(50_000_000);
        assertThat(governor.modelBudgetExhausted()).isFalse();
        assertThat(governor.tryConsumeWebSearch()).isTrue();
    }

    private static UsageGovernor governor(QuotaLimits limits, Clock clock) {
        return new UsageGovernor(limits, clock);
    }

    private static QuotaLimits limits(
            int chars, int inflight, int perMinute, int perDay, int global, long tokens, int searches) {
        return new QuotaLimits(chars, inflight, perMinute, perDay, global, tokens, searches);
    }

    private static MutableClock clock(Instant instant) {
        return new MutableClock(instant);
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return UsageGovernor.ZONE;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}

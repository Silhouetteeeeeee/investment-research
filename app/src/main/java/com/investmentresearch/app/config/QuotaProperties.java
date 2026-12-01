package com.investmentresearch.app.config;

import com.investmentresearch.core.quota.QuotaLimits;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 提问限额与每日预算。某一项配成 0 或负数就关掉这一项。
 * 缺省值见 {@link QuotaLimits}，与 {@code application.yml} 的占位默认一致。
 */
@ConfigurationProperties("app.quota")
public record QuotaProperties(
        Integer maxQuestionChars,
        Integer perCallerInflight,
        Integer perCallerPerMinute,
        Integer perCallerPerDay,
        Integer globalInflight,
        Long dailyModelTokens,
        Integer dailyWebSearches) {

    public QuotaProperties {
        maxQuestionChars =
                maxQuestionChars == null ? QuotaLimits.DEFAULT_MAX_QUESTION_CHARS : maxQuestionChars;
        perCallerInflight =
                perCallerInflight == null
                        ? QuotaLimits.DEFAULT_PER_CALLER_INFLIGHT
                        : perCallerInflight;
        perCallerPerMinute =
                perCallerPerMinute == null
                        ? QuotaLimits.DEFAULT_PER_CALLER_PER_MINUTE
                        : perCallerPerMinute;
        perCallerPerDay =
                perCallerPerDay == null ? QuotaLimits.DEFAULT_PER_CALLER_PER_DAY : perCallerPerDay;
        globalInflight =
                globalInflight == null ? QuotaLimits.DEFAULT_GLOBAL_INFLIGHT : globalInflight;
        dailyModelTokens =
                dailyModelTokens == null ? QuotaLimits.DEFAULT_DAILY_MODEL_TOKENS : dailyModelTokens;
        dailyWebSearches =
                dailyWebSearches == null
                        ? QuotaLimits.DEFAULT_DAILY_WEB_SEARCHES
                        : dailyWebSearches;
    }

    public QuotaLimits limits() {
        return new QuotaLimits(
                maxQuestionChars,
                perCallerInflight,
                perCallerPerMinute,
                perCallerPerDay,
                globalInflight,
                dailyModelTokens,
                dailyWebSearches);
    }
}

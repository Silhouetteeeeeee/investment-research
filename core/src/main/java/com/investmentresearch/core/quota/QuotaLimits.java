package com.investmentresearch.core.quota;

/**
 * 一次进程内的限额。某一项 {@code <= 0} 表示这一项不限制，方便本地把单条旋钮关掉。
 *
 * <p>调用方维度（并发、每分钟、每天）按调用方分桶；全局并发、模型 token、联网搜索是整进程共享的，
 * 因为上游许可和模型账单都不跟调用方走。
 */
public record QuotaLimits(
        int maxQuestionChars,
        int perCallerInflight,
        int perCallerPerMinute,
        int perCallerPerDay,
        int globalInflight,
        long dailyModelTokens,
        int dailyWebSearches) {

    public static final int DEFAULT_MAX_QUESTION_CHARS = 4_000;
    public static final int DEFAULT_PER_CALLER_INFLIGHT = 1;
    public static final int DEFAULT_PER_CALLER_PER_MINUTE = 6;
    public static final int DEFAULT_PER_CALLER_PER_DAY = 40;
    /** 与上游客户端的 4 个并发许可对齐，避免请求在 60 秒超时里空排队。 */
    public static final int DEFAULT_GLOBAL_INFLIGHT = 4;
    public static final long DEFAULT_DAILY_MODEL_TOKENS = 1_500_000L;
    /** 低于百度千帆每天 100 次免费额度，尽量在回落到付费 DeepSeek 搜索之前停住。 */
    public static final int DEFAULT_DAILY_WEB_SEARCHES = 80;

    public static QuotaLimits defaults() {
        return new QuotaLimits(
                DEFAULT_MAX_QUESTION_CHARS,
                DEFAULT_PER_CALLER_INFLIGHT,
                DEFAULT_PER_CALLER_PER_MINUTE,
                DEFAULT_PER_CALLER_PER_DAY,
                DEFAULT_GLOBAL_INFLIGHT,
                DEFAULT_DAILY_MODEL_TOKENS,
                DEFAULT_DAILY_WEB_SEARCHES);
    }

    public static QuotaLimits unlimited() {
        return new QuotaLimits(0, 0, 0, 0, 0, 0L, 0);
    }
}

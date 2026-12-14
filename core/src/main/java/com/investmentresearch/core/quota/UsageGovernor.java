package com.investmentresearch.core.quota;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 进程内的提问限额和每日预算。
 *
 * <p>分桶键是调用方 id，不解析它是令牌还是用户。今天传入的是令牌 principal 名，所有人共用一把令牌时
 * 就共用一个桶；将来 principal 变成用户 id，桶自然按人分开。模型 token 和联网搜索是全局的：账单和
 * 百度免费额度都只有一份。
 *
 * <p>计数只活在内存里，上海时区每日 0 点重置，进程重启也清零。单实例前提下够用，重启等于放行新的一天。
 */
public final class UsageGovernor {
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final String ANONYMOUS = "anonymous";

    public static final String CALLER_BUSY = "你还有正在进行的研究，请等它结束后再问。";
    public static final String TOO_FAST = "提问太频繁，请稍后再试。";
    public static final String DAILY_ASKS = "今日提问次数已用完，请明天再试。";
    public static final String GLOBAL_BUSY = "当前研究人数已满，请稍后再试。";
    public static final String MODEL_BUDGET = "今日模型额度已用完，请明天再试。";
    public static final String WEB_SEARCH_BUDGET = "今日联网搜索额度已用完，本次不会再联网。";

    private final QuotaLimits limits;
    private final Clock clock;
    private final Object lock = new Object();
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    private LocalDate budgetDay;
    private long modelTokens;
    private int webSearches;
    private int globalInflight;

    public UsageGovernor(QuotaLimits limits, Clock clock) {
        this.limits = limits == null ? QuotaLimits.unlimited() : limits;
        this.clock = clock == null ? Clock.system(ZONE) : clock;
    }

    public static UsageGovernor unlimited() {
        return new UsageGovernor(QuotaLimits.unlimited(), Clock.system(ZONE));
    }

    public static String questionTooLong(int maxChars) {
        return "问题过长（最多 " + maxChars + " 个字），请缩短后再问。";
    }

    /**
     * 占一个并发名额并计入频率。拒绝时不占名额、不计次数，调用方把异常文案直接给用户。
     * 用完必须 {@link Admission#close()}，包括失败和断线。
     */
    public Admission admit(String callerId, String question) {
        synchronized (lock) {
            rollDay();
            int chars = chars(question);
            if (limits.maxQuestionChars() > 0 && chars > limits.maxQuestionChars()) {
                throw new QuotaExceeded(questionTooLong(limits.maxQuestionChars()));
            }
            if (modelBudgetExhaustedUnlocked()) {
                throw new QuotaExceeded(MODEL_BUDGET);
            }
            String key = callerKey(callerId);
            Bucket bucket = buckets.computeIfAbsent(key, ignored -> new Bucket());
            Instant now = clock.instant();
            bucket.roll(today(), now);
            if (limits.perCallerPerMinute() > 0
                    && bucket.hits.size() >= limits.perCallerPerMinute()) {
                throw new QuotaExceeded(TOO_FAST);
            }
            if (limits.perCallerPerDay() > 0 && bucket.dayAsks >= limits.perCallerPerDay()) {
                throw new QuotaExceeded(DAILY_ASKS);
            }
            if (limits.perCallerInflight() > 0 && bucket.inflight >= limits.perCallerInflight()) {
                throw new QuotaExceeded(CALLER_BUSY);
            }
            if (limits.globalInflight() > 0 && globalInflight >= limits.globalInflight()) {
                throw new QuotaExceeded(GLOBAL_BUSY);
            }
            boolean trackInflight =
                    limits.perCallerInflight() > 0 || limits.globalInflight() > 0;
            if (trackInflight) {
                bucket.inflight++;
                globalInflight++;
            }
            if (limits.perCallerPerDay() > 0) {
                bucket.dayAsks++;
            }
            if (limits.perCallerPerMinute() > 0) {
                bucket.hits.addLast(now);
            }
            return new Admission(trackInflight ? () -> release(key) : () -> {});
        }
    }

    /** 模型 API 回报的 prompt + completion。正在进行的这一轮允许把额度打穿，下一轮才停。 */
    public void recordModelTokens(int tokens) {
        if (tokens <= 0 || limits.dailyModelTokens() <= 0) {
            return;
        }
        synchronized (lock) {
            rollDay();
            modelTokens += tokens;
        }
    }

    public boolean modelBudgetExhausted() {
        if (limits.dailyModelTokens() <= 0) {
            return false;
        }
        synchronized (lock) {
            rollDay();
            return modelBudgetExhaustedUnlocked();
        }
    }

    /**
     * 联网搜索记 1 次。返回 false 时没有计数，调用方不能再打上游。
     * 不限制时直接放行，避免无上限的计数一直涨。
     */
    public boolean tryConsumeWebSearch() {
        if (limits.dailyWebSearches() <= 0) {
            return true;
        }
        synchronized (lock) {
            rollDay();
            if (webSearches >= limits.dailyWebSearches()) {
                return false;
            }
            webSearches++;
            return true;
        }
    }

    public static String callerKey(String callerId) {
        if (callerId == null || callerId.isBlank()) {
            return ANONYMOUS;
        }
        return callerId;
    }

    private boolean modelBudgetExhaustedUnlocked() {
        return limits.dailyModelTokens() > 0 && modelTokens >= limits.dailyModelTokens();
    }

    private void release(String key) {
        synchronized (lock) {
            Bucket bucket = buckets.get(key);
            if (bucket != null && bucket.inflight > 0) {
                bucket.inflight--;
            }
            if (globalInflight > 0) {
                globalInflight--;
            }
        }
    }

    private void rollDay() {
        LocalDate today = today();
        if (budgetDay == null || !budgetDay.equals(today)) {
            budgetDay = today;
            modelTokens = 0;
            webSearches = 0;
        }
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZONE);
    }

    private static int chars(String question) {
        String text = question == null ? "" : question.strip();
        return text.codePointCount(0, text.length());
    }

    /** 一次已放行的提问。close 归还并发名额，重复调用无效果。 */
    public static final class Admission implements AutoCloseable {
        private final AtomicBoolean open = new AtomicBoolean(true);
        private final Runnable release;

        Admission(Runnable release) {
            this.release = release;
        }

        @Override
        public void close() {
            if (open.compareAndSet(true, false)) {
                release.run();
            }
        }
    }

    private static final class Bucket {
        private int inflight;
        private int dayAsks;
        private LocalDate day;
        private final ArrayDeque<Instant> hits = new ArrayDeque<>();

        private void roll(LocalDate today, Instant now) {
            if (day == null || !day.equals(today)) {
                day = today;
                dayAsks = 0;
                hits.clear();
                return;
            }
            Instant cutoff = now.minusSeconds(60);
            while (!hits.isEmpty() && !hits.peekFirst().isAfter(cutoff)) {
                hits.removeFirst();
            }
        }
    }
}

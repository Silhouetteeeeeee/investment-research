package com.investmentresearch.core.quota;

import com.investmentresearch.core.run.RunRecord;

/**
 * 限额或预算不够，调用方把 {@link #getMessage()} 原样给用户看。
 *
 * <p>{@code run} 只在引擎已经跑起来之后才有：进引擎前被拒绝时没有运行记录。
 */
public final class QuotaExceeded extends RuntimeException {
    private final RunRecord run;

    public QuotaExceeded(String message) {
        this(message, null, null);
    }

    public QuotaExceeded(String message, RunRecord run, Throwable cause) {
        super(message, cause);
        this.run = run;
    }

    public RunRecord run() {
        return run;
    }
}

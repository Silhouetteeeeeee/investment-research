package com.investmentresearch.core.research;

/**
 * 交易引擎执行工具时打开。工具在同一条调用线程里读这个标记，只把已复核档案交回模型。
 * 聊天引擎不打开，用户仍能在档案页看到待核验记录。
 */
public final class TrustScope {
    private static final ThreadLocal<Boolean> REVIEWED_ONLY = new ThreadLocal<>();

    private TrustScope() {}

    public static void open(boolean reviewedOnly) {
        if (reviewedOnly) {
            REVIEWED_ONLY.set(Boolean.TRUE);
        } else {
            REVIEWED_ONLY.remove();
        }
    }

    public static void close() {
        REVIEWED_ONLY.remove();
    }

    public static boolean reviewedOnly() {
        return Boolean.TRUE.equals(REVIEWED_ONLY.get());
    }
}

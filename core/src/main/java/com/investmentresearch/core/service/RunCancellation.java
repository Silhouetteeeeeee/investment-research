package com.investmentresearch.core.service;

import java.util.function.BooleanSupplier;

/**
 * 当前提问线程上的断线标记。
 *
 * <p>放在线程本地而不是引擎方法参数上：调用方仍然走原来的 {@code ask} 五参数，
 * 测试里的 Mockito 桩不用改签名。虚拟线程一次只跑一轮提问。
 */
public final class RunCancellation {
    private static final ThreadLocal<BooleanSupplier> CURRENT = new ThreadLocal<>();

    private RunCancellation() {}

    public static void bind(BooleanSupplier clientGone) {
        CURRENT.set(clientGone == null ? () -> false : clientGone);
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static boolean cancelled() {
        BooleanSupplier supplier = CURRENT.get();
        return supplier != null && supplier.getAsBoolean();
    }
}

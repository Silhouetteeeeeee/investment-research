package com.investmentresearch.core.service;

import java.util.Map;

/** The transport seam under the ask service; the app module adapts it to SSE. */
public interface EventSink {
    void send(Map<String, Object> event);

    void complete();

    /** 客户端已经断开。默认没有这条信号，测试里的收集器不用实现。 */
    default boolean clientGone() {
        return false;
    }
}

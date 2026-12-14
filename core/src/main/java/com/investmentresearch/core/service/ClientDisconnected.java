package com.investmentresearch.core.service;

/** SSE 客户端已经断开。用来停掉引擎，不能当成研究失败落库。 */
public final class ClientDisconnected extends RuntimeException {
    public ClientDisconnected() {
        super("客户端已断开");
    }
}

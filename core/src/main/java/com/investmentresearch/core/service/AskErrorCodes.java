package com.investmentresearch.core.service;

/** 返回给页面的稳定错误码。异常原文只进日志，不进 SSE，也不进消息表。 */
public final class AskErrorCodes {
    public static final String RESEARCH_FAILED = "research_failed";
    public static final String ASSISTANT_UNAVAILABLE = "assistant_unavailable";

    public static final String RESEARCH_FAILED_TEXT = "研究失败";
    public static final String ASSISTANT_UNAVAILABLE_TEXT = "助手不可用";

    private AskErrorCodes() {}
}

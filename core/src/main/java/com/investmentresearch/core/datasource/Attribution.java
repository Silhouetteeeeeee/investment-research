package com.investmentresearch.core.datasource;

/** 一条引用应展示的来源名称与典型延迟。匹配不到时各字段为空串。 */
public record Attribution(String sourceId, String provider, String delay, String license) {
    public static final Attribution NONE = new Attribution("", "", "", "");

    public Attribution {
        sourceId = sourceId == null ? "" : sourceId;
        provider = provider == null ? "" : provider;
        delay = delay == null ? "" : delay;
        license = license == null ? "" : license;
    }

    public boolean known() {
        return !provider.isEmpty();
    }
}

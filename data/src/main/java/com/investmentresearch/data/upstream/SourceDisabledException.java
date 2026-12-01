package com.investmentresearch.data.upstream;

/** 配置关掉了这个上游。适配器按普通失败处理，不再发请求。 */
public final class SourceDisabledException extends RuntimeException {
    private final String sourceId;

    public SourceDisabledException(String sourceId) {
        super("数据源已关闭：" + sourceId);
        this.sourceId = sourceId;
    }

    public String sourceId() {
        return sourceId;
    }
}

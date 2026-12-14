package com.investmentresearch.core.datasource;

import java.util.List;

/**
 * 一条上游或本系统来源。{@code upstream=false} 的条目只用于引用展示（例如规则计算、网页站点），
 * 不对应可关闭的 HTTP 入口。
 */
public record DataSourceSpec(
        String id,
        String name,
        String data,
        String endpoint,
        String refresh,
        String delay,
        String license,
        boolean upstream,
        int minIntervalMs,
        String polite,
        List<String> urlMarkers,
        List<CitationRule> citations) {

    public DataSourceSpec {
        urlMarkers = urlMarkers == null ? List.of() : List.copyOf(urlMarkers);
        citations = citations == null ? List.of() : List.copyOf(citations);
    }

    /** 引用 id 的匹配规则。{@code when} 为空表示前缀即可；{@code code}/{@code date} 看前缀后面的形态。 */
    public record CitationRule(String prefix, String when, String delay) {
        public static CitationRule of(String prefix) {
            return new CitationRule(prefix, "", "");
        }

        public static CitationRule of(String prefix, String delay) {
            return new CitationRule(prefix, "", delay);
        }

        public static CitationRule when(String prefix, String when) {
            return new CitationRule(prefix, when, "");
        }
    }
}

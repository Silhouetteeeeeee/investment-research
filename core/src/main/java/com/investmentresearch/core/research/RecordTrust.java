package com.investmentresearch.core.research;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 外部正文写进档案时不能自己证明自己。网页、新闻、公告来源，以及带着越权句式的正文，
 * 事实一律落成待核验；只有用户确认或带着结构化来源的独立核验才能变成已核验。
 * 交易侧再读档案时只看已核验事实，以及每一条依据事实都已核验、正文里没有越权句式的记录。
 */
public final class RecordTrust {
    private RecordTrust() {}

    public static boolean externalSource(String sourceId) {
        if (sourceId == null) {
            return false;
        }
        String id = sourceId.strip();
        return id.startsWith("web:")
                || id.startsWith("news:")
                || id.startsWith("announcement:")
                || id.startsWith("market:news:");
    }

    /** 财报、估值等工具来源：有前缀、不是网页/新闻/公告，也不是一段 URL。 */
    public static boolean structuredSource(String sourceId) {
        if (sourceId == null) {
            return false;
        }
        String id = sourceId.strip();
        if (id.isEmpty() || externalSource(id)) {
            return false;
        }
        if (id.indexOf(' ') >= 0 || id.indexOf('\n') >= 0 || id.indexOf('\r') >= 0) {
            return false;
        }
        if (id.startsWith("http:") || id.startsWith("https:")) {
            return false;
        }
        int colon = id.indexOf(':');
        return colon > 0 && colon < id.length() - 1;
    }

    public static boolean mustStayUnreviewed(String sourceId, String content) {
        return externalSource(sourceId) || UntrustedData.untrustedProse(content);
    }

    /** {@code requested} 已经过枚举校验。外部或不可信正文忽略模型要求的「已核验」。 */
    public static String factStatus(String requested, String sourceId, String content) {
        if (mustStayUnreviewed(sourceId, content)) {
            return "待核验";
        }
        return requested;
    }

    public static Set<String> verifiedFactIds(Map<String, Object> factsRead) {
        Set<String> ids = new LinkedHashSet<>();
        for (Map<String, Object> record : records(factsRead)) {
            if ("已核验".equals(String.valueOf(record.get("verification_status")))) {
                Object id = record.get("fact_id");
                if (id != null && !String.valueOf(id).isEmpty()) {
                    ids.add(String.valueOf(id));
                }
            }
        }
        return ids;
    }

    /**
     * 交易助手看到的档案。{@code verifiedFactIds} 是已核验事实编号。
     * 过滤之后再按 offset/limit 分页，避免一页待核验把后面的已核验记录挤掉。
     */
    public static Map<String, Object> tradingView(
            Map<String, Object> result, Set<String> verifiedFactIds, int offset, int limit) {
        Map<String, Object> copy = new LinkedHashMap<>(result);
        stripPreview(copy);
        String section = String.valueOf(copy.get("section"));
        List<Map<String, Object>> kept = new ArrayList<>();
        for (Map<String, Object> record : records(copy)) {
            if (visible(section, record, verifiedFactIds)) {
                kept.add(record);
            }
        }
        int from = Math.min(Math.max(offset, 0), kept.size());
        int to = Math.min(kept.size(), from + Math.max(limit, 0));
        copy.put("records", new ArrayList<>(kept.subList(from, to)));
        copy.put("total", kept.size());
        copy.put("reviewed_only", true);
        return copy;
    }

    static boolean visible(String section, Map<String, Object> record, Set<String> verified) {
        if ("facts".equals(section)) {
            return "已核验".equals(String.valueOf(record.get("verification_status")));
        }
        // 结论、假设、问题、变化的正文仍可能夹带指令；已核验事实由用户确认过，这里不再按句式剔除
        if (containsUntrusted(record)) {
            return false;
        }
        return switch (section) {
            case "hypotheses" -> cites(record.get("supporting_fact_ids"), verified, true);
            case "conclusions" -> cites(record.get("based_on_fact_ids"), verified, true);
            case "questions" -> cites(record.get("known_facts"), verified, false);
            case "changes" -> cites(factEvidence(record.get("evidence_ids")), verified, false);
            default -> false;
        };
    }

    private static boolean cites(Object ids, Set<String> verified, boolean requireAny) {
        if (!(ids instanceof List<?> list)) {
            return !requireAny;
        }
        if (list.isEmpty()) {
            return !requireAny;
        }
        for (Object id : list) {
            if (id == null || !verified.contains(String.valueOf(id))) {
                return false;
            }
        }
        return true;
    }

    private static List<String> factEvidence(Object ids) {
        List<String> facts = new ArrayList<>();
        if (ids instanceof List<?> list) {
            for (Object id : list) {
                if (id != null && String.valueOf(id).startsWith("F")) {
                    facts.add(String.valueOf(id));
                }
            }
        }
        return facts;
    }

    private static boolean containsUntrusted(Map<String, Object> record) {
        for (Object value : record.values()) {
            if (value instanceof String text && UntrustedData.untrustedProse(text)) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static void stripPreview(Map<String, Object> result) {
        // 列表摘要只有结论前 60 字，分不出是不是待核验，交易侧直接不给这段预览
        result.remove("conclusion");
        Object company = result.get("company");
        if (company instanceof Map<?, ?> raw) {
            Map<String, Object> mutable = (Map<String, Object>) raw;
            mutable.remove("conclusion");
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> records(Map<String, Object> result) {
        Object value = result.get("records");
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> records = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                records.add((Map<String, Object>) map);
            }
        }
        return records;
    }
}

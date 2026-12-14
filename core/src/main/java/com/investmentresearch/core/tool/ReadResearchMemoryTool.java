package com.investmentresearch.core.tool;

import com.investmentresearch.core.domain.Source;
import com.investmentresearch.core.domain.ToolResult;
import com.investmentresearch.core.port.ResearchMemoryPort;
import com.investmentresearch.core.research.RecordTrust;
import com.investmentresearch.core.research.TrustScope;
import com.investmentresearch.core.service.CompanyResolver;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Port of {@code assistant/tools.py:read_research_memory}. */
public final class ReadResearchMemoryTool extends CompanyTool {
    private final ResearchMemoryPort memory;

    public ReadResearchMemoryTool(
            ResearchMemoryPort memory, CompanyResolver resolver, ToolSchemas schemas) {
        super(resolver, schemas, "read_research_memory");
        this.memory = memory;
    }

    @Override
    protected ToolResult run(String code, Map<String, Object> arguments) {
        String section = MemoryToolSupport.text(arguments.get("section"));
        String status = MemoryToolSupport.text(arguments.get("status"));
        int limit = orDefault(arguments, "limit", 200);
        int offset = orDefault(arguments, "offset", 0);
        boolean trading = TrustScope.reviewedOnly();
        // 交易侧先取一页足够大的结果再过滤，避免待核验记录占满默认的 200 条
        Map<String, Object> result =
                memory.read(
                        code,
                        section,
                        MemoryToolSupport.text(arguments.get("record_id")),
                        trading && "facts".equals(section) ? "已核验" : status,
                        trading ? 500 : limit,
                        trading ? 0 : offset);
        if (trading) {
            Set<String> verified =
                    "facts".equals(section)
                            ? RecordTrust.verifiedFactIds(result)
                            : RecordTrust.verifiedFactIds(
                                    memory.read(code, "facts", "", "已核验", 500, 0));
            result = RecordTrust.tradingView(result, verified, offset, limit);
        }
        String fetched = MemoryToolSupport.fetchedNow();
        section = String.valueOf(result.get("section"));
        List<Source> sources = new ArrayList<>();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = (List<Map<String, Object>>) result.get("records");
        for (Map<String, Object> record : records) {
            sources.add(MemoryToolSupport.source(code, section, record, fetched));
        }
        return ToolResult.ok(code, null, sources, result);
    }
}

package com.investmentresearch.app.api;

import com.investmentresearch.core.port.ResearchMemoryPort;
import com.investmentresearch.core.research.MemoryException;
import com.investmentresearch.core.research.MemoryRules;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Port of {@code assistant/api.py:394-431}: 档案列表与单公司详情。 */
@RestController
public class ResearchController {
    private final ResearchMemoryPort memory;

    public ResearchController(ResearchMemoryPort memory) {
        this.memory = memory;
    }

    @GetMapping("/api/research/companies")
    public Map<String, Object> companies(
            @RequestParam(value = "query", defaultValue = "") String query) {
        return Map.of("companies", memory.companies(query));
    }

    @GetMapping("/api/research/companies/{code}")
    public ResponseEntity<Map<String, Object>> company(
            @PathVariable("code") String code,
            @RequestParam(value = "limit", required = false) String limit,
            @RequestParam(value = "offset", required = false) String offset,
            @RequestParam(value = "status", defaultValue = "") String status,
            @RequestParam(value = "section", defaultValue = "") String section) {
        if (!code.matches("\\d{6}")) {
            return notFound();
        }
        int pageSize = Math.min(Math.max(parseInt(limit, 200), 1), 500);
        int pageOffset = Math.max(parseInt(offset, 0), 0);
        if (!section.isEmpty()) {
            if (!MemoryRules.SECTIONS.contains(section)) {
                return ResponseEntity.badRequest()
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("error", "unknown section"));
            }
            try {
                return ResponseEntity.ok(
                        memory.read(code, section, "", status, pageSize, pageOffset));
            } catch (MemoryException error) {
                return notFound();
            }
        }
        Map<String, Object> detail = memory.detail(code, status, limit == null ? null : pageSize);
        return detail == null ? notFound() : ResponseEntity.ok(detail);
    }

    /**
     * 用户确认一条待核验事实，或在确认时附上结构化来源表示独立核验。
     * 模型的 update_research_record 不能走这条路径。
     */
    @PostMapping("/api/research/companies/{code}/facts/{factId}/confirm")
    public ResponseEntity<Map<String, Object>> confirm(
            @PathVariable("code") String code,
            @PathVariable("factId") String factId,
            @RequestBody(required = false) Map<String, Object> body) {
        if (!code.matches("\\d{6}")) {
            return notFound();
        }
        String basis = "";
        if (body != null && body.get("basis") != null) {
            basis = String.valueOf(body.get("basis")).strip();
        }
        try {
            return ResponseEntity.ok(memory.confirmFact(code, factId, basis));
        } catch (MemoryException error) {
            String message = error.getMessage() == null ? "" : error.getMessage();
            if (message.contains("尚未建档")
                    || message.contains("记录不存在")
                    || message.contains("公司代码")
                    || message.contains("事实编号")) {
                return notFound();
            }
            return ResponseEntity.badRequest()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("error", message));
        }
    }

    private static int parseInt(String raw, int fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException error) {
            return fallback;
        }
    }

    private static ResponseEntity<Map<String, Object>> notFound() {
        return ResponseEntity.status(404)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", "not found"));
    }
}

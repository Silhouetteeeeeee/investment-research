package com.investmentresearch.app.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.investmentresearch.app.config.UiProperties;
import com.investmentresearch.core.tool.ToolMetrics;
import com.investmentresearch.core.tool.ToolRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class MetricsControllerTest {

    @Test
    @SuppressWarnings("unchecked")
    void metrics_reports_system_usage_and_tool_stats() {
        ToolMetrics toolMetrics = new ToolMetrics();
        toolMetrics.record("get_finance", 12, true);
        MetricsController controller =
                new MetricsController(new ToolRegistry(List.of(), toolMetrics), new UiProperties(true));

        Map<String, Object> body = controller.metrics().getBody();

        Map<String, Object> system = (Map<String, Object>) body.get("system");
        assertThat(system)
                .containsKeys(
                        "cpu",
                        "processCpu",
                        "cores",
                        "heapUsed",
                        "heapMax",
                        "nonHeapUsed",
                        "memoryUsed",
                        "memoryTotal",
                        "uptimeMs",
                        "threads");
        assertThat((List<?>) body.get("tools")).hasSize(1);
    }

    @Test
    void metrics_are_hidden_unless_the_admin_flag_is_on() {
        MetricsController controller =
                new MetricsController(new ToolRegistry(List.of(), new ToolMetrics()), new UiProperties(false));

        ResponseEntity<Map<String, Object>> response = controller.metrics();

        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody()).isNull();
    }
}

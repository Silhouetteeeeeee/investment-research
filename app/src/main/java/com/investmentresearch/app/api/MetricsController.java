package com.investmentresearch.app.api;

import com.investmentresearch.app.config.UiProperties;
import com.investmentresearch.core.tool.ToolRegistry;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 进程 CPU、内存和工具耗时。默认不对外：没打开管理员开关时直接 404，页面上也不出现入口。
 * 打开后仍要带原来的访问口令。
 */
@RestController
public class MetricsController {
    private final ToolRegistry tools;
    private final boolean admin;

    public MetricsController(ToolRegistry tools, UiProperties ui) {
        this.tools = tools;
        this.admin = ui.admin();
    }

    @GetMapping("/api/metrics")
    public ResponseEntity<Map<String, Object>> metrics() {
        if (!admin) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("system", system());
        body.put("tools", tools.metrics().snapshot());
        return ResponseEntity.ok(body);
    }

    private static Map<String, Object> system() {
        com.sun.management.OperatingSystemMXBean os =
                (com.sun.management.OperatingSystemMXBean)
                        ManagementFactory.getOperatingSystemMXBean();
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        MemoryUsage nonHeap = ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage();
        long memoryTotal = os.getTotalMemorySize();
        long memoryFree = os.getFreeMemorySize();

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("cpu", os.getCpuLoad());
        metrics.put("processCpu", os.getProcessCpuLoad());
        metrics.put("cores", os.getAvailableProcessors());
        metrics.put("heapUsed", heap.getUsed());
        metrics.put("heapMax", heap.getMax());
        metrics.put("nonHeapUsed", nonHeap.getUsed());
        metrics.put("memoryUsed", Math.max(0, memoryTotal - memoryFree));
        metrics.put("memoryTotal", memoryTotal);
        metrics.put("uptimeMs", ManagementFactory.getRuntimeMXBean().getUptime());
        metrics.put("threads", ManagementFactory.getThreadMXBean().getThreadCount());
        return metrics;
    }
}

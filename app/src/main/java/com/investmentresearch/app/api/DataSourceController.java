package com.investmentresearch.app.api;

import com.investmentresearch.core.datasource.DataSourceCatalog;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 数据源登记表。页面用它给旧对话的引用补上来源名称和延迟。 */
@RestController
public class DataSourceController {
    @GetMapping("/api/data-sources")
    public Map<String, Object> list() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("notice", DataSourceCatalog.NOTICE);
        body.put("sources", DataSourceCatalog.pageCatalog());
        return body;
    }
}

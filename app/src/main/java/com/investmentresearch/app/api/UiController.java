package com.investmentresearch.app.api;

import com.investmentresearch.app.config.UiProperties;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 页面启动时问一次：监控入口要不要显示。口令校验仍走原来的过滤器，这里不新增登录方式。 */
@RestController
public class UiController {
    private final UiProperties ui;

    public UiController(UiProperties ui) {
        this.ui = ui;
    }

    @GetMapping("/api/ui")
    public Map<String, Object> ui() {
        return Map.of("admin", ui.admin());
    }
}

package com.investmentresearch.app.api;

import com.investmentresearch.app.privacy.PrivacyService;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** 导出或删除当前这台服务上的个人数据。鉴权仍是原来的访问口令，不另做账号。 */
@RestController
public class PrivacyController {
    private final PrivacyService service;

    public PrivacyController(PrivacyService service) {
        this.service = service;
    }

    @GetMapping("/api/privacy/export")
    public ResponseEntity<Map<String, Object>> export() {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"my-data.json\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(service.export());
    }

    @PostMapping("/api/privacy/delete")
    public ResponseEntity<Map<String, Object>> delete() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(service.deleteAll());
    }
}

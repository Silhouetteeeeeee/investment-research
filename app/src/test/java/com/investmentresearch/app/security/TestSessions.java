package com.investmentresearch.app.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.boot.test.web.client.TestRestTemplate;

/** 测试里用初始主人登录，取出会话 Cookie。口令与测试配置一致，不是生产密钥。 */
public final class TestSessions {
    public static final String USERNAME = "owner";
    public static final String PASSWORD = "owner-pass-1234";

    private TestSessions() {}

    public static String cookie(TestRestTemplate rest) {
        return cookie(rest, "/api/login");
    }

    public static String cookie(TestRestTemplate rest, String loginUrl) {
        ResponseEntity<String> response =
                rest.postForEntity(
                        loginUrl, Map.of("username", USERNAME, "password", PASSWORD), String.class);
        assertThat(response.getStatusCode().is2xxSuccessful())
                .as(response.getBody())
                .isTrue();
        List<String> headers = response.getHeaders().get(HttpHeaders.SET_COOKIE);
        assertThat(headers).isNotEmpty();
        String header = headers.get(0);
        int end = header.indexOf(';');
        return end < 0 ? header : header.substring(0, end);
    }
}

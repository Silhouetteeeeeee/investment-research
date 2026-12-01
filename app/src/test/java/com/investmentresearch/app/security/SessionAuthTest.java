package com.investmentresearch.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.investmentresearch.app.Application;
import com.investmentresearch.core.agent.AssistantEngine;
import com.investmentresearch.core.auth.ActingUser;
import com.investmentresearch.core.port.ConversationRepository;
import com.investmentresearch.core.port.ResearchMemoryPort;
import com.investmentresearch.core.port.RunStore;
import com.investmentresearch.core.port.TradingRepository;
import com.investmentresearch.core.domain.trade.Position;
import jakarta.servlet.http.Cookie;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(
        classes = Application.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:sqlite:file:target/session-auth-" + "test.db?busy_timeout=5000",
            "spring.web.resources.static-locations=classpath:/test-web/",
            "management.server.port=0",
            "app.trading.enabled=false"
        })
@AutoConfigureMockMvc
class SessionAuthTest {
    @Autowired MockMvc mvc;
    @Autowired TestRestTemplate rest;
    @Autowired ConversationRepository conversations;
    @Autowired ResearchMemoryPort memory;
    @Autowired TradingRepository trading;
    @Autowired RunStore runs;
    @LocalManagementPort int managementPort;

    @MockitoBean AssistantEngine engine;

    @Test
    void api_without_session_returns_401_and_creates_no_http_session() throws Exception {
        MvcResult result =
                mvc.perform(get("/api/conversations"))
                        .andExpect(status().isUnauthorized())
                        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                        .andExpect(jsonPath("$.error").value("unauthorized"))
                        .andReturn();
        assertThat(result.getRequest().getSession(false)).isNull();
    }

    @Test
    void login_logout_and_wrong_password() throws Exception {
        mvc.perform(
                        post("/api/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"username\":\"owner\",\"password\":\"nope-nope-1234\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_credentials"));

        MvcResult loggedIn =
                mvc.perform(
                                post("/api/login")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                "{\"username\":\"owner\",\"password\":\"owner-pass-1234\"}"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.role").value("OWNER"))
                        .andReturn();
        Cookie cookie = loggedIn.getResponse().getCookie(SessionCookies.NAME);
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getValue()).doesNotContain("owner-pass");

        mvc.perform(get("/api/me").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("owner"));
        mvc.perform(get("/api/conversations").cookie(cookie)).andExpect(status().isOk());

        mvc.perform(post("/api/logout").cookie(cookie)).andExpect(status().isOk());
        mvc.perform(get("/api/me").cookie(cookie)).andExpect(status().isUnauthorized());
    }

    @Test
    void weak_password_is_rejected_and_a_user_cannot_open_accounts() throws Exception {
        Cookie owner = login("owner", "owner-pass-1234");
        String name = "ada-" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(
                        post("/api/admin/users")
                                .cookie(owner)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"username\":\"" + name + "\",\"password\":\"short\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(
                        post("/api/admin/users")
                                .cookie(owner)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"username\":\""
                                                + name
                                                + "\",\"password\":\"ada-pass-123456\"}"))
                .andExpect(status().isCreated());

        Cookie ada = login(name, "ada-pass-123456");
        mvc.perform(
                        post("/api/admin/users")
                                .cookie(ada)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"username\":\"bea\",\"password\":\"bea-pass-123456\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void repeated_failures_lock_the_account() throws Exception {
        Cookie owner = login("owner", "owner-pass-1234");
        String name = "lock-" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(
                        post("/api/admin/users")
                                .cookie(owner)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"username\":\""
                                                + name
                                                + "\",\"password\":\"lock-pass-123456\"}"))
                .andExpect(status().isCreated());
        for (int i = 0; i < 4; i++) {
            mvc.perform(
                            post("/api/login")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            "{\"username\":\""
                                                    + name
                                                    + "\",\"password\":\"wrong-pass-1234\"}"))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(
                        post("/api/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"username\":\""
                                                + name
                                                + "\",\"password\":\"wrong-pass-1234\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value("locked"));
    }

    @Test
    void one_user_cannot_read_or_delete_another_users_data() throws Exception {
        Cookie owner = login("owner", "owner-pass-1234");
        String name = "iso-" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(
                        post("/api/admin/users")
                                .cookie(owner)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"username\":\""
                                                + name
                                                + "\",\"password\":\"iso-pass-123456\"}"))
                .andExpect(status().isCreated());

        long conversationId =
                ActingUser.call(
                        new ActingUser.Principal(1, "owner", "OWNER"),
                        () -> {
                            long id = conversations.create("机密", "600519", "贵州茅台");
                            conversations.append(id, "user", Map.of("text", "只有主人看得到"));
                            conversations.append(
                                    id,
                                    "assistant",
                                    Map.of(
                                            "text", "答案",
                                            "run", Map.of("id", "20261201T120000-abcdef12")));
                            memory.append(
                                    "600519",
                                    "facts",
                                    Map.of(
                                            "fact_type", "经营数据",
                                            "content", "主人的研究事实 " + name,
                                            "report_period", "2026-09-30",
                                            "source_id", "finance:600519:" + name),
                                    "贵州茅台");
                            trading.savePosition(new Position("600519", "贵州茅台", 10, 100L));
                            runs.write(
                                    Map.of(
                                            "run_id", "20261201T120000-abcdef12",
                                            "version", 1,
                                            "question", "机密问题"));
                            return id;
                        });

        Cookie other = login(name, "iso-pass-123456");
        mvc.perform(get("/api/conversations").cookie(other))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));
        mvc.perform(get("/api/conversations/" + conversationId).cookie(other))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/conversations/" + conversationId + "/delete").cookie(other))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/research/companies").cookie(other))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.companies[?(@.code=='600519')]").doesNotExist());
        mvc.perform(get("/api/trading/state").cookie(other))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.positions").isEmpty());
        mvc.perform(
                        get(
                                "/api/conversations/"
                                        + conversationId
                                        + "/runs/20261201T120000-abcdef12")
                                .cookie(other))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/conversations/" + conversationId).cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].text").value("只有主人看得到"));
        mvc.perform(
                        get(
                                "/api/conversations/"
                                        + conversationId
                                        + "/runs/20261201T120000-abcdef12")
                                .cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.question").value("机密问题"));
        mvc.perform(get("/api/trading/state").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.positions[0].code").value("600519"));
    }

    @Test
    void health_and_index_need_no_session() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk()).andExpect(content().string("ok"));
        mvc.perform(get("/")).andExpect(status().isOk());
        ResponseEntity<String> response =
                rest.getForEntity(
                        "http://127.0.0.1:" + managementPort + "/actuator/health", String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        mvc.perform(get("/actuator/health")).andExpect(status().isNotFound());
    }

    private Cookie login(String username, String password) throws Exception {
        MvcResult result =
                mvc.perform(
                                post("/api/login")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                "{\"username\":\""
                                                        + username
                                                        + "\",\"password\":\""
                                                        + password
                                                        + "\"}"))
                        .andExpect(status().isOk())
                        .andReturn();
        return result.getResponse().getCookie(SessionCookies.NAME);
    }
}

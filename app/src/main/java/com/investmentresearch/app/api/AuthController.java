package com.investmentresearch.app.api;

import com.investmentresearch.app.security.AuthService;
import com.investmentresearch.app.security.SessionCookies;
import com.investmentresearch.core.auth.ActingUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 登录、登出、当前用户，以及主人开户。不提供公开注册，避免把模型额度暴露给路人。 */
@RestController
public class AuthController {
    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/api/login")
    public ResponseEntity<Map<String, Object>> login(
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request,
            HttpServletResponse response) {
        String username = text(body, "username");
        String password = text(body, "password");
        AuthService.LoginResult result = auth.login(username, password, request.getRemoteAddr());
        return switch (result) {
            case AuthService.LoginResult.Success success -> {
                long remaining = success.absoluteExpiresAt() - System.currentTimeMillis();
                SessionCookies.write(
                        request, response, success.token(), (int) Math.max(1, remaining / 1000L));
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("username", success.principal().username());
                payload.put("role", success.principal().role());
                yield ResponseEntity.ok(payload);
            }
            case AuthService.LoginResult.Invalid ignored ->
                    json(HttpStatus.UNAUTHORIZED, Map.of("error", "invalid_credentials"));
            case AuthService.LoginResult.Locked locked ->
                    json(
                            HttpStatus.TOO_MANY_REQUESTS,
                            Map.of(
                                    "error", "locked",
                                    "retry_after_seconds", locked.retryAfterSeconds()));
        };
    }

    @PostMapping("/api/logout")
    public Map<String, Object> logout(HttpServletRequest request, HttpServletResponse response) {
        auth.logout(SessionCookies.read(request));
        SessionCookies.clear(request, response);
        return Map.of("ok", true);
    }

    @GetMapping("/api/me")
    public Map<String, Object> me() {
        ActingUser.Principal principal = ActingUser.require();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", principal.id());
        payload.put("username", principal.username());
        payload.put("role", principal.role());
        return payload;
    }

    @PostMapping("/api/admin/users")
    public ResponseEntity<Map<String, Object>> createUser(
            @RequestBody(required = false) Map<String, Object> body) {
        try {
            String username = auth.createUser(text(body, "username"), text(body, "password"));
            return json(HttpStatus.CREATED, Map.of("username", username, "role", "USER"));
        } catch (IllegalArgumentException error) {
            return json(HttpStatus.BAD_REQUEST, Map.of("error", error.getMessage()));
        } catch (IllegalStateException error) {
            return json(HttpStatus.CONFLICT, Map.of("error", error.getMessage()));
        }
    }

    private static String text(Map<String, Object> body, String key) {
        if (body == null || body.get(key) == null) {
            return "";
        }
        return String.valueOf(body.get(key));
    }

    private static ResponseEntity<Map<String, Object>> json(HttpStatus status, Map<String, Object> body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}

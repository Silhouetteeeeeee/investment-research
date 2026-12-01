package com.investmentresearch.app.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;

/** HttpOnly + SameSite=Lax。Secure 跟着当前请求是否为 HTTPS，本地 HTTP 调试仍能登录。 */
public final class SessionCookies {
    public static final String NAME = "IR_SESSION";
    public static final Duration ABSOLUTE = Duration.ofDays(7);
    public static final Duration IDLE = Duration.ofHours(12);

    private SessionCookies() {}

    public static String read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (NAME.equals(cookie.getName())
                    && cookie.getValue() != null
                    && !cookie.getValue().isBlank()) {
                return cookie.getValue();
            }
        }
        return null;
    }

    public static void write(
            HttpServletRequest request, HttpServletResponse response, String token, int maxAgeSeconds) {
        Cookie cookie = base(request, token, maxAgeSeconds);
        response.addCookie(cookie);
    }

    public static void clear(HttpServletRequest request, HttpServletResponse response) {
        response.addCookie(base(request, "", 0));
    }

    private static Cookie base(HttpServletRequest request, String value, int maxAgeSeconds) {
        Cookie cookie = new Cookie(NAME, value);
        cookie.setHttpOnly(true);
        cookie.setSecure(request.isSecure());
        cookie.setPath("/");
        cookie.setMaxAge(maxAgeSeconds);
        cookie.setAttribute("SameSite", "Lax");
        return cookie;
    }
}

package com.investmentresearch.app.security;

import com.investmentresearch.core.auth.ActingUser;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** 用会话 Cookie 建立当前用户。工作线程不会继承这里的 ThreadLocal，调用方要自己带走用户。 */
final class SessionAuthFilter extends OncePerRequestFilter {
    private final SessionResolver sessions;

    SessionAuthFilter(SessionResolver sessions) {
        this.sessions = sessions;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            sessions
                    .resolve(request, response)
                    .ifPresent(
                            principal -> {
                                ActingUser.set(principal);
                                SecurityContextHolder.getContext()
                                        .setAuthentication(
                                                new UsernamePasswordAuthenticationToken(
                                                        principal,
                                                        null,
                                                        List.of(
                                                                new SimpleGrantedAuthority(
                                                                        "ROLE_" + principal.role()))));
                            });
            chain.doFilter(request, response);
        } finally {
            ActingUser.clear();
            SecurityContextHolder.clearContext();
        }
    }
}

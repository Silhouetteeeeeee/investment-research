package com.investmentresearch.app.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(OwnerProperties.class)
public class SecurityConfig {
    private static final String[] PUBLIC_PATHS = {
        "/health",
        "/",
        "/index.html",
        "/app.js",
        "/styles.css",
        "/boot.js",
        "/assets/**",
        "/favicon.ico",
        "/error",
        // 管理端口共用这条链；不放开的话容器 HEALTHCHECK 会拿到 401。
        "/actuator/health"
    };

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, SessionResolver sessions)
            throws Exception {
        return http
                // 接口只收 JSON，浏览器跨站表单带不上 application/json；再加 SameSite=Lax。
                // 不开放 CORS，跨站的 fetch 在预检就被浏览器拦住。
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                // SSE 在 ASYNC 派发时会再过一次链，此时没有 SecurityContext。
                .authorizeHttpRequests(
                        auth ->
                                auth.dispatcherTypeMatchers(DispatcherType.ASYNC)
                                        .permitAll()
                                        .requestMatchers(PUBLIC_PATHS)
                                        .permitAll()
                                        .requestMatchers(HttpMethod.POST, "/api/login", "/api/logout")
                                        .permitAll()
                                        .requestMatchers("/api/admin/**")
                                        .hasRole("OWNER")
                                        .anyRequest()
                                        .authenticated())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(
                        ex ->
                                ex.authenticationEntryPoint(
                                                (request, response, exception) ->
                                                        write(
                                                                response,
                                                                HttpServletResponse.SC_UNAUTHORIZED,
                                                                "{\"error\":\"unauthorized\"}"))
                                        .accessDeniedHandler(
                                                (request, response, exception) ->
                                                        write(
                                                                response,
                                                                HttpServletResponse.SC_FORBIDDEN,
                                                                "{\"error\":\"forbidden\"}")))
                .addFilterBefore(
                        new SessionAuthFilter(sessions), UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    private static void write(HttpServletResponse response, int status, String body)
            throws java.io.IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(body);
    }
}

package com.investmentresearch.app.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(ApiTokenProperties.class)
public class SecurityConfig {
    /**
     * 页面是同源静态文件。Vue 运行时编译模板要用 Function 构造器，所以脚本源放行 unsafe-eval；
     * 没有内联脚本。样式通过样式表和脚本改 CSSOM，不放行 unsafe-inline。
     */
    public static final String CONTENT_SECURITY_POLICY =
            "default-src 'self'; "
                    + "script-src 'self' 'unsafe-eval'; "
                    + "style-src 'self'; "
                    + "img-src 'self' data: blob: https:; "
                    + "font-src 'self' data:; "
                    + "connect-src 'self'; "
                    + "media-src 'self'; "
                    + "object-src 'none'; "
                    + "base-uri 'self'; "
                    + "frame-ancestors 'none'; "
                    + "form-action 'self'";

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
        // The management port inherits this chain; without it the container
        // HEALTHCHECK (and the bare-metal health probe) would get a 401.
        "/actuator/health"
    };

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http, ApiTokenProperties properties) throws Exception {
        return http.csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .headers(
                        headers ->
                                headers.contentSecurityPolicy(
                                                csp ->
                                                        csp.policyDirectives(
                                                                CONTENT_SECURITY_POLICY))
                                        .addHeaderWriter(
                                                new StaticHeadersWriter(
                                                        HttpHeaders.CONTENT_LANGUAGE, "zh-CN")))
                // SSE responses complete on an ASYNC dispatch, which the chain re-authorizes
                // with no SecurityContext; without this every streamed answer would 401.
                .authorizeHttpRequests(
                        auth ->
                                auth.dispatcherTypeMatchers(DispatcherType.ASYNC)
                                        .permitAll()
                                        .requestMatchers(PUBLIC_PATHS)
                                        .permitAll()
                                        .anyRequest()
                                        .authenticated())
                // No sessions: a 401 otherwise saves the request into a new JSESSIONID.
                .sessionManagement(
                        sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(
                        ex ->
                                ex.authenticationEntryPoint(
                                        (request, response, exception) -> {
                                            response.setStatus(
                                                    HttpServletResponse.SC_UNAUTHORIZED);
                                            response.setCharacterEncoding("UTF-8");
                                            response.setContentType(
                                                    MediaType.APPLICATION_JSON_VALUE);
                                            response.getWriter().write("{\"error\":\"unauthorized\"}");
                                        }))
                .addFilterBefore(
                        new TokenAuthFilter(properties), UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}

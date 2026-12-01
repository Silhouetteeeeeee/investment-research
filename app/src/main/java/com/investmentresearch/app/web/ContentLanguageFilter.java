package com.investmentresearch.app.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 页面和接口都是中文。在响应写出之前标上语言，避免沿用容器默认的 en-US。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class ContentLanguageFilter extends OncePerRequestFilter {
    public static final String LANGUAGE = "zh-CN";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader(HttpHeaders.CONTENT_LANGUAGE, LANGUAGE);
        chain.doFilter(request, response);
        // 视图渲染里的 setLocale 会覆盖前面写的头；响应还没提交时再写一次。
        if (!response.isCommitted()) {
            response.setHeader(HttpHeaders.CONTENT_LANGUAGE, LANGUAGE);
        }
    }
}

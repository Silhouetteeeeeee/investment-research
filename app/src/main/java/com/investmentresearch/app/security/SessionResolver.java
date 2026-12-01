package com.investmentresearch.app.security;

import com.investmentresearch.core.auth.ActingUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;

/** 过滤器只依赖这个接口，页面测试不必拉起数据库。 */
public interface SessionResolver {
    Optional<ActingUser.Principal> resolve(HttpServletRequest request, HttpServletResponse response);
}

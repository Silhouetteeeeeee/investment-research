package com.investmentresearch.app.security;

import com.investmentresearch.core.quota.UsageGovernor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 当前请求的限额分桶键。
 *
 * <p>今天 {@link TokenAuthFilter} 放进去的 principal 名是 {@code api-token}，所有持有同一把令牌的请求
 * 共用一个桶。账号体系把 Authentication 的名字换成用户 id 之后，不用改计数器就会按人生效。
 */
public final class CallerIds {
    private CallerIds() {}

    public static String current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return UsageGovernor.ANONYMOUS;
        }
        String name = authentication.getName();
        if (name == null || name.isBlank() || "anonymousUser".equals(name)) {
            return UsageGovernor.ANONYMOUS;
        }
        return name;
    }
}

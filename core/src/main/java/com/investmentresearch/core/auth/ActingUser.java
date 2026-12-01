package com.investmentresearch.core.auth;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * 当前请求或后台任务正在代表的用户。
 *
 * <p>工具执行和交易阶段会换线程，ThreadLocal 不会自己跟过去。调用方要在新线程入口用
 * {@link #call} 再装一次，仓库层只认这里的用户，避免把别的人的数据串进来。
 */
public final class ActingUser {
    public record Principal(long id, String username, String role) {
        public Principal {
            if (id <= 0) {
                throw new IllegalArgumentException("用户 id 无效");
            }
            if (username == null || username.isBlank()) {
                throw new IllegalArgumentException("用户名为空");
            }
            if (!"OWNER".equals(role) && !"USER".equals(role)) {
                throw new IllegalArgumentException("未知角色");
            }
        }

        public boolean owner() {
            return "OWNER".equals(role);
        }
    }

    private static final ThreadLocal<Principal> CURRENT = new ThreadLocal<>();

    private ActingUser() {}

    public static Optional<Principal> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static Principal require() {
        Principal current = CURRENT.get();
        if (current == null) {
            throw new IllegalStateException("缺少当前用户");
        }
        return current;
    }

    public static long requireId() {
        return require().id();
    }

    public static void set(Principal principal) {
        if (principal == null) {
            throw new IllegalArgumentException("用户不能为空");
        }
        CURRENT.set(principal);
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static void run(Principal principal, Runnable action) {
        call(principal, () -> {
            action.run();
            return null;
        });
    }

    public static <T> T call(Principal principal, Supplier<T> action) {
        Principal previous = CURRENT.get();
        set(principal);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }
}

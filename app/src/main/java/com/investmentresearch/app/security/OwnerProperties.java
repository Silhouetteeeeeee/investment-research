package com.investmentresearch.app.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 初始主人只在库里的口令还是迁移占位符时启用一次。之后再改环境变量不会重置口令。
 * toString 不输出密码。
 */
@ConfigurationProperties(prefix = "app.owner")
public record OwnerProperties(String username, String password) {
    public OwnerProperties {
        username = username == null || username.isBlank() ? "owner" : username.strip();
        password = password == null ? "" : password;
    }

    @Override
    public String toString() {
        return "OwnerProperties[username=" + username + ", password=<redacted>]";
    }
}

package com.investmentresearch.app.security;

/** 口令哈希。实现放在 app，避免 data 模块依赖 Spring Security。 */
public interface PasswordHasher {
    String hash(String password);

    boolean matches(String password, String hash);

    /** 用户不存在时也做一次比对，缩短「有没有这个用户」的时间差。 */
    void dummyMatch(String password);
}

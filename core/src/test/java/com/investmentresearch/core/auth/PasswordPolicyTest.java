package com.investmentresearch.core.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PasswordPolicyTest {
    @Test
    void accepts_a_mixed_password_and_rejects_the_weak_ones() {
        assertThat(PasswordPolicy.violation("owner", "owner-pass-1234")).isNull();
        assertThat(PasswordPolicy.violation("owner", "short1")).contains("12");
        assertThat(PasswordPolicy.violation("owner", "alllettersall")).contains("数字");
        assertThat(PasswordPolicy.violation("owner", "123456789012")).contains("字母");
        assertThat(PasswordPolicy.violation("owner-name-1", "owner-name-1")).contains("用户名");
        assertThat(PasswordPolicy.violation("owner-name-1", "Owner-Name-1")).contains("用户名");
        assertThat(PasswordPolicy.violation("ada", "a".repeat(73))).contains("72");
    }

    @Test
    void username_is_a_short_ascii_token() {
        assertThat(PasswordPolicy.usernameViolation("ada")).isNull();
        assertThat(PasswordPolicy.usernameViolation("ab")).isNotNull();
        assertThat(PasswordPolicy.usernameViolation("有空格")).isNotNull();
        assertThat(PasswordPolicy.usernameViolation("bad name")).isNotNull();
    }
}

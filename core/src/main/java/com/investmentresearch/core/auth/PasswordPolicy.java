package com.investmentresearch.core.auth;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** 口令强度。BCrypt 只取前 72 字节，超长密码会被静默截断，所以这里直接拒绝。 */
public final class PasswordPolicy {
    public static final int MIN_LENGTH = 12;
    public static final int MAX_BYTES = 72;
    public static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._-]{3,32}");

    private PasswordPolicy() {}

    /** 合格返回 null；否则返回给用户看的原因，不含口令本身。 */
    public static String violation(String username, String password) {
        if (password == null || password.length() < MIN_LENGTH) {
            return "密码至少 " + MIN_LENGTH + " 个字符";
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            return "密码不能超过 " + MAX_BYTES + " 个字节";
        }
        boolean letter = password.chars().anyMatch(Character::isLetter);
        boolean digit = password.chars().anyMatch(Character::isDigit);
        if (!letter || !digit) {
            return "密码需要同时包含字母和数字";
        }
        if (username != null && password.equalsIgnoreCase(username)) {
            return "密码不能与用户名相同";
        }
        return null;
    }

    public static String usernameViolation(String username) {
        if (username == null || !USERNAME.matcher(username).matches()) {
            return "用户名需为 3 到 32 位字母、数字、点、下划线或短横线";
        }
        return null;
    }
}

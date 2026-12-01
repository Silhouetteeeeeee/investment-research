package com.investmentresearch.app.security;

import com.investmentresearch.core.auth.ActingUser;
import com.investmentresearch.core.auth.PasswordPolicy;
import com.investmentresearch.data.account.SessionStore;
import com.investmentresearch.data.account.UserAccountStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** 登录、登出、主人开户。失败次数和锁定时间落在账号上，进程重启也不会清零。 */
@Service
public class AuthService {
    private static final int LOCK_AFTER = 5;
    private static final Duration MAX_LOCK = Duration.ofHours(1);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserAccountStore accounts;
    private final SessionStore sessions;
    private final PasswordHasher hasher;
    private final IpLoginThrottle throttle;
    private final Clock clock;

    public AuthService(
            UserAccountStore accounts,
            SessionStore sessions,
            PasswordHasher hasher,
            IpLoginThrottle throttle,
            Clock clock) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.hasher = hasher;
        this.throttle = throttle;
        this.clock = clock;
    }

    public sealed interface LoginResult {
        record Success(ActingUser.Principal principal, String token, long absoluteExpiresAt)
                implements LoginResult {}

        record Invalid() implements LoginResult {}

        record Locked(long retryAfterSeconds) implements LoginResult {}
    }

    public LoginResult login(String username, String password, String ip) {
        Instant now = clock.instant();
        Optional<Duration> ipBlock = throttle.blocked(ip == null ? "" : ip, now);
        if (ipBlock.isPresent()) {
            return new LoginResult.Locked(Math.max(1, ipBlock.get().toSeconds()));
        }
        String name = username == null ? "" : username.strip();
        String secret = password == null ? "" : password;
        Optional<UserAccountStore.Row> found = accounts.findByUsername(name);
        if (found.isEmpty()) {
            hasher.dummyMatch(secret);
            throttle.recordFailure(ip == null ? "" : ip, now);
            return new LoginResult.Invalid();
        }
        UserAccountStore.Row row = found.get();
        if (row.lockedUntil() != null && row.lockedUntil() > now.toEpochMilli()) {
            long seconds = Math.max(1, (row.lockedUntil() - now.toEpochMilli() + 999) / 1000);
            return new LoginResult.Locked(seconds);
        }
        if (!hasher.matches(secret, row.passwordHash())) {
            throttle.recordFailure(ip == null ? "" : ip, now);
            int attempts = accounts.recordFailure(row.id());
            Long until = lockUntil(attempts, now);
            if (until != null) {
                accounts.lockUntil(row.id(), until);
                long seconds = Math.max(1, (until - now.toEpochMilli() + 999) / 1000);
                return new LoginResult.Locked(seconds);
            }
            return new LoginResult.Invalid();
        }
        accounts.clearFailures(row.id());
        String token = newToken();
        long created = now.toEpochMilli();
        long absolute = created + SessionCookies.ABSOLUTE.toMillis();
        long idle = created + SessionCookies.IDLE.toMillis();
        sessions.insert(hash(token), row.id(), created, absolute, idle);
        return new LoginResult.Success(
                new ActingUser.Principal(row.id(), row.username(), row.role()), token, absolute);
    }

    public void logout(String token) {
        if (token != null && !token.isBlank()) {
            sessions.delete(hash(token));
        }
    }

    public record Resolved(ActingUser.Principal principal, long absoluteExpiresAt) {}

    public Optional<Resolved> resolve(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        long now = clock.millis();
        sessions.deleteExpired(now);
        String tokenHash = hash(token);
        Optional<SessionStore.Session> session = sessions.find(tokenHash);
        if (session.isEmpty()) {
            return Optional.empty();
        }
        SessionStore.Session row = session.get();
        if (row.idleExpiresAt() <= now || row.absoluteExpiresAt() <= now) {
            sessions.delete(tokenHash);
            return Optional.empty();
        }
        long idle = Math.min(now + SessionCookies.IDLE.toMillis(), row.absoluteExpiresAt());
        if (row.idleExpiresAt() < idle - 60_000L) {
            sessions.touch(tokenHash, idle);
        }
        return accounts
                .findById(row.userId())
                .filter(user -> !"PENDING".equals(user.passwordHash()))
                .map(
                        user ->
                                new Resolved(
                                        new ActingUser.Principal(
                                                user.id(), user.username(), user.role()),
                                        row.absoluteExpiresAt()));
    }

    public String createUser(String username, String password) {
        String name = username == null ? "" : username.strip();
        String nameProblem = PasswordPolicy.usernameViolation(name);
        if (nameProblem != null) {
            throw new IllegalArgumentException(nameProblem);
        }
        String passwordProblem = PasswordPolicy.violation(name, password);
        if (passwordProblem != null) {
            throw new IllegalArgumentException(passwordProblem);
        }
        if (accounts.findByUsername(name).isPresent()) {
            throw new IllegalStateException("用户名已存在");
        }
        accounts.insertUser(name, hasher.hash(password));
        return name;
    }

    /** 第 5 次失败锁 30 秒，之后翻倍，最长 1 小时。 */
    static Long lockUntil(int attempts, Instant now) {
        if (attempts < LOCK_AFTER) {
            return null;
        }
        int shift = Math.min(attempts - LOCK_AFTER, 7);
        long seconds = Math.min(MAX_LOCK.toSeconds(), 30L << shift);
        return now.toEpochMilli() + seconds * 1000L;
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hash(String token) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", error);
        }
    }
}

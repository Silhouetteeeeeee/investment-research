package com.investmentresearch.data.account;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 登录会话。表里只有令牌哈希，明文只在签发当次的 Cookie 里出现。 */
@Repository
public class SessionStore {
    private final JdbcTemplate jdbc;

    public SessionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Session(long userId, long absoluteExpiresAt, long idleExpiresAt) {}

    public void insert(
            String tokenHash, long userId, long createdAt, long absoluteExpiresAt, long idleExpiresAt) {
        jdbc.update(
                "INSERT INTO user_session"
                        + " (token_hash, user_id, created_at, absolute_expires_at, idle_expires_at)"
                        + " VALUES (?, ?, ?, ?, ?)",
                tokenHash,
                userId,
                createdAt,
                absoluteExpiresAt,
                idleExpiresAt);
    }

    public Optional<Session> find(String tokenHash) {
        List<Session> rows =
                jdbc.query(
                        "SELECT user_id, absolute_expires_at, idle_expires_at FROM user_session"
                                + " WHERE token_hash = ?",
                        (rs, row) ->
                                new Session(
                                        rs.getLong(1), rs.getLong(2), rs.getLong(3)),
                        tokenHash);
        return rows.stream().findFirst();
    }

    public void touch(String tokenHash, long idleExpiresAt) {
        jdbc.update(
                "UPDATE user_session SET idle_expires_at = ? WHERE token_hash = ?",
                idleExpiresAt,
                tokenHash);
    }

    public void delete(String tokenHash) {
        jdbc.update("DELETE FROM user_session WHERE token_hash = ?", tokenHash);
    }

    public void deleteExpired(long now) {
        jdbc.update(
                "DELETE FROM user_session WHERE idle_expires_at <= ? OR absolute_expires_at <= ?",
                now,
                now);
    }
}

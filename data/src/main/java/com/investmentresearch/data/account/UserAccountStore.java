package com.investmentresearch.data.account;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 账号与初始模拟资金。口令只以哈希形式进出，这里不负责校验强度。 */
@Repository
public class UserAccountStore {
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS");
    private static final long OPENING_CENTS = 100_000_000L;

    private final JdbcTemplate jdbc;

    public UserAccountStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Row(
            long id,
            String username,
            String passwordHash,
            String role,
            int failedAttempts,
            Long lockedUntil) {}

    public Optional<Row> findByUsername(String username) {
        List<Row> rows =
                jdbc.query(
                        "SELECT id, username, password_hash, role, failed_attempts, locked_until"
                                + " FROM app_user WHERE username = ? COLLATE NOCASE",
                        (rs, row) -> map(rs),
                        username);
        return rows.stream().findFirst();
    }

    public Optional<Row> findById(long id) {
        List<Row> rows =
                jdbc.query(
                        "SELECT id, username, password_hash, role, failed_attempts, locked_until"
                                + " FROM app_user WHERE id = ?",
                        (rs, row) -> map(rs),
                        id);
        return rows.stream().findFirst();
    }

    public Optional<Row> findOwner() {
        List<Row> rows =
                jdbc.query(
                        "SELECT id, username, password_hash, role, failed_attempts, locked_until"
                                + " FROM app_user WHERE role = 'OWNER' ORDER BY id LIMIT 1",
                        (rs, row) -> map(rs));
        return rows.stream().findFirst();
    }

    public List<Row> list() {
        return jdbc.query(
                "SELECT id, username, password_hash, role, failed_attempts, locked_until"
                        + " FROM app_user ORDER BY id",
                (rs, row) -> map(rs));
    }

    /** 只在密码仍是迁移占位符时调用，避免每次重启都把主人的口令改掉。 */
    public void activateOwner(long id, String username, String passwordHash) {
        jdbc.update(
                "UPDATE app_user SET username = ?, password_hash = ?, failed_attempts = 0,"
                        + " locked_until = NULL WHERE id = ? AND password_hash = 'PENDING'",
                username,
                passwordHash,
                id);
    }

    public long insertUser(String username, String passwordHash) {
        String now = TIMESTAMP.format(LocalDateTime.now());
        jdbc.update(
                "INSERT INTO app_user (username, password_hash, role, failed_attempts, created_at)"
                        + " VALUES (?, ?, 'USER', 0, ?)",
                username,
                passwordHash,
                now);
        Long id =
                jdbc.queryForObject(
                        "SELECT id FROM app_user WHERE username = ? COLLATE NOCASE",
                        Long.class,
                        username);
        if (id == null) {
            throw new IllegalStateException("创建用户后读不到 id");
        }
        jdbc.update(
                "INSERT INTO trade_account (user_id, initial_cents, cash_cents, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?)",
                id,
                OPENING_CENTS,
                OPENING_CENTS,
                now,
                now);
        return id;
    }

    public int recordFailure(long id) {
        jdbc.update(
                "UPDATE app_user SET failed_attempts = failed_attempts + 1 WHERE id = ?", id);
        Integer attempts =
                jdbc.queryForObject(
                        "SELECT failed_attempts FROM app_user WHERE id = ?", Integer.class, id);
        return attempts == null ? 0 : attempts;
    }

    public void lockUntil(long id, long lockedUntilMillis) {
        jdbc.update("UPDATE app_user SET locked_until = ? WHERE id = ?", lockedUntilMillis, id);
    }

    public void clearFailures(long id) {
        jdbc.update(
                "UPDATE app_user SET failed_attempts = 0, locked_until = NULL WHERE id = ?", id);
    }

    private static Row map(java.sql.ResultSet rs) throws java.sql.SQLException {
        long locked = rs.getLong("locked_until");
        return new Row(
                rs.getLong("id"),
                rs.getString("username"),
                rs.getString("password_hash"),
                rs.getString("role"),
                rs.getInt("failed_attempts"),
                rs.wasNull() ? null : locked);
    }
}

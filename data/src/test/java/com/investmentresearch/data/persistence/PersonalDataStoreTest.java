package com.investmentresearch.data.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class PersonalDataStoreTest {
    @TempDir Path tempDir;

    private JdbcTemplate jdbc;
    private PersonalDataStore store;

    @BeforeEach
    void setUp() {
        String url =
                "jdbc:sqlite:"
                        + tempDir.resolve("app.db").toAbsolutePath().toString().replace('\\', '/');
        Flyway.configure()
                .dataSource(url, null, null)
                .locations("classpath:db/migration/sqlite")
                .load()
                .migrate();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url);
        dataSource.setDriverClassName("org.sqlite.JDBC");
        jdbc = new JdbcTemplate(dataSource);
        store =
                new PersonalDataStore(
                        jdbc, new DataSourceTransactionManager(dataSource), new DailyReportStore(jdbc));
    }

    @Test
    void erase_removes_authored_rows_and_keeps_market_cache() {
        jdbc.update(
                "insert into stock (code, name, refreshed_at) values ('600519', '贵州茅台', '2026-12-01')");
        jdbc.update("update trade_account set cash_cents = 1 where id = 1");
        jdbc.update(
                "insert into trade_journal (trade_date, phase, text, created_at)"
                        + " values ('2026-12-01', 'close', '今天没做', '2026-12-01T15:00:00.000000')");
        jdbc.update(
                "insert into daily_reports (trade_date, saved_at, payload) values ('2026-12-01', '2026-12-01', '{}')");
        jdbc.update(
                "insert into company_memory (code, name, created_at, updated_at)"
                        + " values ('600519', '贵州茅台', '2026-12-01', '2026-12-01')");
        insertConclusion("C1");
        insertConclusion("C2");
        jdbc.update(
                "insert into memory_change (code, change_id, from_conclusion_id, to_conclusion_id, operation,"
                        + " old_conclusion, new_conclusion, trigger_event, trigger_date, reason, impact, created_at)"
                        + " values ('600519', 'CH1', 'C1', 'C2', 'revise', '旧', '新', '年报', '2026-12-01', '因为', '影响', '2026-12-01')");

        int rows = store.eraseAuthoredRecords();

        assertThat(rows).isGreaterThan(0);
        assertThat(count("company_memory")).isZero();
        assertThat(count("memory_conclusion")).isZero();
        assertThat(count("memory_change")).isZero();
        assertThat(count("trade_journal")).isZero();
        assertThat(count("daily_reports")).isZero();
        assertThat(jdbc.queryForObject("select cash_cents from trade_account where id = 1", Long.class))
                .isEqualTo(100_000_000L);
        assertThat(count("stock")).isEqualTo(1);
        assertThat(store.dailyReports(10)).isEmpty();
    }

    @Test
    void erase_puts_the_append_only_trigger_back() {
        store.eraseAuthoredRecords();
        jdbc.update(
                "insert into company_memory (code, name, created_at, updated_at)"
                        + " values ('600519', '贵州茅台', '2026-12-01', '2026-12-01')");
        insertConclusion("C1");
        insertConclusion("C2");
        jdbc.update(
                "insert into memory_change (code, change_id, from_conclusion_id, to_conclusion_id, operation,"
                        + " old_conclusion, new_conclusion, trigger_event, trigger_date, reason, impact, created_at)"
                        + " values ('600519', 'CH1', 'C1', 'C2', 'revise', '旧', '新', '年报', '2026-12-01', '因为', '影响', '2026-12-01')");

        assertThatThrownBy(() -> jdbc.update("delete from memory_change"))
                .hasMessageContaining("append-only");
        assertThat(count("memory_change")).isEqualTo(1);
    }

    private void insertConclusion(String id) {
        jdbc.update(
                "insert into memory_conclusion (code, conclusion_id, title, statement, status, created_at, updated_at)"
                        + " values ('600519', ?, ?, '陈述', '有效', '2026-12-01', '2026-12-01')",
                id,
                id);
    }

    private int count(String table) {
        Integer count = jdbc.queryForObject("select count(*) from " + table, Integer.class);
        return count == null ? 0 : count;
    }
}

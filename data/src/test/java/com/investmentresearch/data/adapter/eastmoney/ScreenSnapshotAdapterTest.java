package com.investmentresearch.data.adapter.eastmoney;

import static org.assertj.core.api.Assertions.assertThat;

import com.investmentresearch.core.domain.Source;
import com.investmentresearch.core.domain.ToolResult;
import com.investmentresearch.core.domain.screen.ScreenFilter;
import com.investmentresearch.core.domain.screen.ScreenQuote;
import com.investmentresearch.core.domain.screen.StockScreenQuery;
import com.investmentresearch.data.persistence.ScreenSnapshotStore;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ScreenSnapshotAdapterTest {
    private static final String FETCHED_AT = "2026-11-08 16:00:00";

    @TempDir Path tempDir;

    private ScreenSnapshotStore store;
    private ScreenSnapshotAdapter adapter;

    @BeforeEach
    void setUp() {
        String url =
                "jdbc:sqlite:"
                        + tempDir.resolve("app.db").toAbsolutePath().toString().replace('\\', '/');
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url);
        dataSource.setDriverClassName("org.sqlite.JDBC");
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration/sqlite")
                .load()
                .migrate();
        store = new ScreenSnapshotStore(new JdbcTemplate(dataSource));
        adapter =
                new ScreenSnapshotAdapter(
                        store,
                        Clock.fixed(Instant.parse("2026-11-10T04:00:00Z"), ZoneId.of("Asia/Shanghai")));
    }

    @Test
    void empty_quote_table_fails_with_sync_hint() {
        ToolResult result = adapter.screen(query(new ScreenFilter("pe", "<=", 20)));

        assertThat(result.ok()).isFalse();
        assertThat(result.error()).isEqualTo("筛选失败：行情快照尚未同步");
    }

    @Test
    void quote_only_query_works_when_finance_table_is_empty() {
        seedQuotes();

        ToolResult result = adapter.screen(query(new ScreenFilter("pe", "<=", 20)));

        assertThat(result.ok()).isTrue();
        assertThat(result.data()).containsEntry("mode", "filters");
        assertThat(candidates(result)).extracting(row -> row.get("code"))
                .containsExactly("600000");
    }

    @Test
    void finance_query_fails_when_finance_table_is_empty() {
        seedQuotes();

        ToolResult result = adapter.screen(query(new ScreenFilter("roe", ">=", 10)));

        assertThat(result.ok()).isFalse();
        assertThat(result.error()).isEqualTo("筛选失败：财务数据尚未同步");
    }

    @Test
    void result_carries_latest_trade_date_and_sources() {
        seedQuotes();

        ToolResult result = adapter.screen(query(new ScreenFilter("pe", "<=", 20)));

        assertThat(result.asOf()).isEqualTo("2026-11-07");
        assertThat(result.sources())
                .extracting(Source::id)
                .containsExactly("quote:600000:2026-11-07");
        assertThat(result.sources()).extracting(Source::fetchedAt).containsOnly(FETCHED_AT);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> candidates(ToolResult result) {
        return (List<Map<String, Object>>) result.data().get("candidates");
    }

    private void seedQuotes() {
        store.replaceQuotes(
                List.of(
                        quote("600000", "浦发银行", 10.0, 10.0),
                        quote("600519", "贵州茅台", 30.0, 1500.0)),
                FETCHED_AT);
    }

    private static ScreenQuote quote(String code, String name, double pe, double price) {
        return new ScreenQuote(code, name, "银行", price, 1.0, 10.0, 1.0, pe, 1.0, 100.0, "2026-11-07");
    }

    private static StockScreenQuery query(ScreenFilter filter) {
        return new StockScreenQuery(List.of(filter), List.of(), 20);
    }
}

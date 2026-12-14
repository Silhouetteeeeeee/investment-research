package com.investmentresearch.data.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.investmentresearch.core.domain.screen.ScreenFinance;
import com.investmentresearch.core.domain.screen.ScreenQuote;
import com.investmentresearch.data.adapter.eastmoney.ScreenFinanceSource;
import com.investmentresearch.data.adapter.eastmoney.ScreenMarketSource;
import com.investmentresearch.data.persistence.ScreenSnapshotStore;
import com.investmentresearch.data.upstream.UpstreamException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class ScreenDataSyncTest {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    /** 北京时间 2026-11-09 16:00。 */
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-09T08:00:00Z"), SHANGHAI);
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 9);

    @TempDir Path tempDir;

    private JdbcTemplate jdbc;
    private ScreenSnapshotStore store;
    private ScreenMarketSource market;
    private ScreenFinanceSource finance;
    private ScreenDataSync sync;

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
        jdbc = new JdbcTemplate(dataSource);
        store = new ScreenSnapshotStore(jdbc);
        market = mock(ScreenMarketSource.class);
        finance = mock(ScreenFinanceSource.class);
        sync =
                new ScreenDataSync(
                        market,
                        finance,
                        store,
                        new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                        CLOCK,
                        true, () -> true);
    }

    @Test
    void sync_replaces_quotes_and_upserts_all_finance_periods() {
        when(market.fetchAll()).thenReturn(List.of(quote("600519", "2026-11-09")));
        stubAllPeriods();

        sync.sync();

        assertThat(store.loadQuotes())
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.code()).isEqualTo("600519");
                            assertThat(row.tradeDate()).isEqualTo("2026-11-09");
                        });
        assertThat(store.loadFinance())
                .extracting(ScreenFinance::reportDate)
                .containsExactlyInAnyOrderElementsOf(ScreenFinanceSource.reportPeriods(TODAY));
        assertThat(jdbc.queryForObject("select fetched_at from screen_quote", String.class))
                .isEqualTo("2026-11-09 16:00:00");
    }

    @Test
    void quote_fetch_failure_leaves_both_tables_untouched() {
        store.replaceQuotes(List.of(quote("000001", "2026-11-06")), "2026-11-06 15:30:00");
        store.upsertFinance(List.of(finance("2026-09-30")), "2026-11-06 15:30:00");
        when(market.fetchAll()).thenThrow(new UpstreamException(500, "https://example.test"));

        sync.sync();

        assertThat(store.loadQuotes()).singleElement().extracting(ScreenQuote::code).isEqualTo("000001");
        assertThat(store.loadFinance())
                .singleElement()
                .extracting(ScreenFinance::reportDate)
                .isEqualTo("2026-09-30");
        verifyNoInteractions(finance);
    }

    @Test
    void one_bad_finance_period_still_writes_the_others() {
        when(market.fetchAll()).thenReturn(List.of(quote("600519", "2026-11-09")));
        List<String> periods = ScreenFinanceSource.reportPeriods(TODAY);
        String bad = periods.get(0);
        for (String period : periods) {
            if (period.equals(bad)) {
                when(finance.fetch(period))
                        .thenThrow(new UpstreamException(500, "https://example.test"));
            } else {
                when(finance.fetch(period)).thenReturn(List.of(finance(period)));
            }
        }

        sync.sync();

        assertThat(store.loadFinance())
                .extracting(ScreenFinance::reportDate)
                .containsExactlyInAnyOrderElementsOf(periods.subList(1, periods.size()));
    }

    @Test
    void catch_up_runs_only_when_data_is_older_than_three_days() {
        when(market.fetchAll()).thenReturn(List.of(quote("600519", "2026-11-09")));
        stubAllPeriods();

        // 空表：必须补跑
        sync.catchUp();
        verify(market, times(1)).fetchAll();

        // 距今 3 天以内：不补跑
        store.replaceQuotes(List.of(quote("600519", "2026-11-06")), "2026-11-06 15:30:00");
        sync.catchUp();
        store.replaceQuotes(List.of(quote("600519", "2026-11-09")), "2026-11-09 15:30:00");
        sync.catchUp();
        verify(market, times(1)).fetchAll();

        // 超过 3 天：补跑
        store.replaceQuotes(List.of(quote("600519", "2026-11-05")), "2026-11-05 15:30:00");
        sync.catchUp();
        verify(market, times(2)).fetchAll();
    }

    @Test
    void disabled_sync_never_calls_upstream() {
        ScreenDataSync disabled =
                new ScreenDataSync(
                        market,
                        finance,
                        store,
                        new TransactionTemplate(mock(PlatformTransactionManager.class)),
                        CLOCK,
                        false, () -> true);

        disabled.sync();
        disabled.daily();
        disabled.catchUp();

        verifyNoInteractions(market, finance);
    }

    @Test
    void follower_skips_daily_job_and_startup_even_with_no_snapshot() {
        ScreenSnapshotStore empty = mock(ScreenSnapshotStore.class);
        ScreenDataSync follower = new ScreenDataSync(market, finance, empty,
                new TransactionTemplate(mock(PlatformTransactionManager.class)), CLOCK, true, () -> false);
        follower.daily();
        follower.catchUp();
        follower.sync();
        verifyNoInteractions(empty, market, finance);
    }

    private void stubAllPeriods() {
        for (String period : ScreenFinanceSource.reportPeriods(TODAY)) {
            when(finance.fetch(period)).thenReturn(List.of(finance(period)));
        }
    }

    private static ScreenQuote quote(String code, String tradeDate) {
        return new ScreenQuote(
                code, "股票" + code, "行业", 10.0, 1.0, 1.0, 1.0, 10.0, 1.0, 100.0, tradeDate);
    }

    private static ScreenFinance finance(String reportDate) {
        return new ScreenFinance(
                "600519", reportDate, 1.0, 1.0e9, 1.0e8, 15.0, 30.0, 12.0, 20.0, 5.5, "2026-10-25");
    }
}

package com.investmentresearch.data.persistence;

import com.investmentresearch.core.port.PersonalDataPort;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 用户主动「删除我的全部数据」时清掉自己写下的记录。
 *
 * <p>结论变化平时禁止删除（触发器只追加）。这是用户明确要求擦除自己的档案，所以先卸下这条触发器，
 * 删完再装回去，平时的只追加规则不变。行情缓存表不在删除名单里。
 */
@Component
public class PersonalDataStore implements PersonalDataPort {
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS");
    private static final String RESTORE_CHANGE_DELETE_TRIGGER =
            """
            CREATE TRIGGER IF NOT EXISTS memory_change_no_delete
            BEFORE DELETE ON memory_change
            BEGIN SELECT RAISE(ABORT, 'conclusion changes are append-only'); END
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final DailyReportStore reports;

    public PersonalDataStore(
            JdbcTemplate jdbc, PlatformTransactionManager transactions, DailyReportStore reports) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.reports = reports;
    }

    @Override
    public List<Map<String, Object>> dailyReports(int limit) {
        return reports.load(Math.max(1, limit));
    }

    @Override
    public int eraseAuthoredRecords() {
        Integer rows =
                tx.execute(
                        status -> {
                            jdbc.execute("DROP TRIGGER IF EXISTS memory_change_no_delete");
                            try {
                                int deleted = 0;
                                deleted += jdbc.update("DELETE FROM memory_change");
                                deleted += jdbc.update("DELETE FROM memory_question");
                                deleted += jdbc.update("DELETE FROM memory_hypothesis");
                                deleted += jdbc.update("DELETE FROM memory_fact");
                                deleted += jdbc.update("DELETE FROM memory_conclusion");
                                deleted += jdbc.update("DELETE FROM company_memory");
                                deleted += jdbc.update("DELETE FROM trade_plan_item");
                                deleted += jdbc.update("DELETE FROM trade_order");
                                deleted += jdbc.update("DELETE FROM trade_plan");
                                deleted += jdbc.update("DELETE FROM trade_journal");
                                deleted += jdbc.update("DELETE FROM trade_position");
                                deleted += jdbc.update("DELETE FROM trading_phase");
                                deleted += jdbc.update("DELETE FROM trading_tick");
                                deleted += jdbc.update("DELETE FROM trading_equity");
                                deleted += jdbc.update("DELETE FROM daily_reports");
                                deleted +=
                                        jdbc.update(
                                                "UPDATE trade_account SET cash_cents = initial_cents,"
                                                        + " updated_at = ? WHERE id = 1",
                                                LocalDateTime.now().format(TIMESTAMP));
                                return deleted;
                            } finally {
                                jdbc.execute(RESTORE_CHANGE_DELETE_TRIGGER);
                            }
                        });
        return rows == null ? 0 : rows;
    }
}

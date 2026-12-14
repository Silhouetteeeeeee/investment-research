package com.investmentresearch.data.sync;

import com.investmentresearch.core.domain.screen.ScreenFinance;
import com.investmentresearch.core.domain.screen.ScreenQuote;
import com.investmentresearch.core.port.SingleInstanceLock;
import com.investmentresearch.data.adapter.eastmoney.ScreenFinanceSource;
import com.investmentresearch.data.adapter.eastmoney.ScreenMarketSource;
import com.investmentresearch.data.persistence.ScreenSnapshotStore;
import com.investmentresearch.data.upstream.UpstreamException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 筛选快照同步：先抓行情，再逐期抓财务，全部成功后在同一个事务里整天替换行情、合并财务。
 * 任一步失败都不动已有的快照，避免半张表让选股结果凭空丢行。
 */
@Component
public class ScreenDataSync {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Logger LOG = LoggerFactory.getLogger(ScreenDataSync.class);

    private final ScreenMarketSource market;
    private final ScreenFinanceSource finance;
    private final ScreenSnapshotStore store;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final boolean enabled;
    private final SingleInstanceLock instanceLock;

    @Autowired
    public ScreenDataSync(
            ScreenMarketSource market,
            ScreenFinanceSource finance,
            ScreenSnapshotStore store,
            PlatformTransactionManager transactionManager,
            @Value("${app.screen.sync-enabled:true}") boolean enabled, SingleInstanceLock instanceLock) {
        this(
                market,
                finance,
                store,
                new TransactionTemplate(transactionManager),
                Clock.system(SHANGHAI),
                enabled, instanceLock);
    }

    ScreenDataSync(
            ScreenMarketSource market,
            ScreenFinanceSource finance,
            ScreenSnapshotStore store,
            TransactionTemplate transactionTemplate,
            Clock clock,
            boolean enabled, SingleInstanceLock instanceLock) {
        this.market = market;
        this.finance = finance;
        this.store = store;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.enabled = enabled;
        this.instanceLock = instanceLock;
    }

    /** 收盘后一次：15:30 时东财当日数据已结算，工作日跑即可（节假日抓到的是上一交易日）。 */
    @Scheduled(cron = "0 30 15 * * MON-FRI", zone = "Asia/Shanghai")
    public void daily() {
        sync();
    }

    /** 启动补跑：快照缺失或已落后超过 3 天（含停机跨周末）才抓，避免每次重启都打上游。 */
    @EventListener(ApplicationReadyEvent.class)
    public void catchUp() {
        if (!enabled || !instanceLock.leader()) {
            return;
        }
        String latest = store.latestTradeDate();
        LocalDate today = LocalDate.now(clock);
        if (latest != null && !LocalDate.parse(latest).isBefore(today.minusDays(3))) {
            return;
        }
        sync();
    }

    public void sync() {
        if (!enabled || !instanceLock.leader()) {
            return;
        }

        List<ScreenQuote> quotes;
        try {
            quotes = market.fetchAll();
        } catch (UpstreamException error) {
            LOG.warn("筛选行情抓取失败，保留上一份快照：{}", error.getMessage());
            return;
        }
        if (quotes.isEmpty()) {
            LOG.warn("筛选行情为空，放弃本次同步");
            return;
        }

        List<String> periods = ScreenFinanceSource.reportPeriods(LocalDate.now(clock));
        List<ScreenFinance> financeRows = new ArrayList<>();
        int failed = 0;
        for (String period : periods) {
            try {
                financeRows.addAll(finance.fetch(period));
            } catch (UpstreamException error) {
                failed++;
                LOG.warn("财务报告期 {} 抓取失败，继续其余期：{}", period, error.getMessage());
            }
        }
        // 全部报告期失败说明上游整体不可用，此时连行情也不写，保持上一份完整快照
        if (failed == periods.size()) {
            LOG.warn("所有财务报告期抓取失败，放弃本次同步");
            return;
        }

        String fetchedAt = LocalDateTime.now(clock).format(TIMESTAMP);
        transactionTemplate.executeWithoutResult(
                status -> {
                    store.replaceQuotes(quotes, fetchedAt);
                    store.upsertFinance(financeRows, fetchedAt);
                });
        LOG.info("筛选快照同步完成：行情 {} 行，财务 {} 行，失败 {} 期", quotes.size(), financeRows.size(), failed);
    }
}

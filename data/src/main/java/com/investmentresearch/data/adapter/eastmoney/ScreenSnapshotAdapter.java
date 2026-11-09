package com.investmentresearch.data.adapter.eastmoney;

import com.investmentresearch.core.domain.ToolResult;
import com.investmentresearch.core.domain.screen.ScreenFinance;
import com.investmentresearch.core.domain.screen.ScreenQuote;
import com.investmentresearch.core.domain.screen.StockScreenQuery;
import com.investmentresearch.core.port.StockScreenPort;
import com.investmentresearch.core.research.StockScreen;
import com.investmentresearch.data.persistence.ScreenSnapshotStore;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 筛选端口读本地快照，不做上游 IO；行情整表为空时直接提示尚未同步，
 * 财务为空的判断交给 {@link StockScreen}（只有财务类条件才需要财报）。
 */
@Component
public class ScreenSnapshotAdapter implements StockScreenPort {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final ScreenSnapshotStore store;
    private final Clock clock;

    @Autowired
    public ScreenSnapshotAdapter(ScreenSnapshotStore store) {
        this(store, Clock.system(SHANGHAI));
    }

    ScreenSnapshotAdapter(ScreenSnapshotStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    @Override
    public ToolResult screen(StockScreenQuery query) {
        List<ScreenQuote> quotes = store.loadQuotes();
        if (quotes.isEmpty()) {
            return ToolResult.failure(null, "筛选失败：行情快照尚未同步");
        }
        List<ScreenFinance> finances = store.loadFinance();
        return StockScreen.screen(
                query,
                quotes,
                finances,
                store.latestTradeDate(),
                store.latestFetchedAt(),
                LocalDate.now(clock));
    }
}

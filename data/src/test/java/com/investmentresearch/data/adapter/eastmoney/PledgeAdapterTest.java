package com.investmentresearch.data.adapter.eastmoney;

import static org.assertj.core.api.Assertions.assertThat;

import com.investmentresearch.core.domain.ToolResult;
import com.investmentresearch.data.persistence.StockMapper;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PledgeAdapterTest {
    @TempDir Path tempDir;

    private String url;
    private EastmoneyTestSupport.Db db;
    private PledgeAdapter adapter;

    @BeforeEach
    void setUp() throws Exception {
        url = EastmoneyTestSupport.copySnapshot(tempDir);
        db = EastmoneyTestSupport.openDb(url);
        adapter =
                new PledgeAdapter(
                        EastmoneyTestSupport.cacheStore(url),
                        db.session().getMapper(StockMapper.class),
                        EastmoneyTestSupport.offline(),
                        "http://127.0.0.1:1",
                        EastmoneyTestSupport.CLOCK_END);
    }

    @Test
    void matches_golden_for_every_cached_company() throws Exception {
        EastmoneyTestSupport.exec(
                db.session(), "update company_pledges set fetched_at = '2026-10-31 09:00:00'");
        List<Path> goldens = EastmoneyTestSupport.goldens("get_pledges");
        assertThat(goldens).isNotEmpty();
        for (Path file : goldens) {
            String code = EastmoneyTestSupport.golden(file).path("default_company").asText();
            EastmoneyTestSupport.assertMatchesGolden(file, adapter.pledges(code, 3));
        }
    }

    /**
     * 000858 最近一期是 2026-10-23。30 天整不提示，第 31 天提示，天数按注入时钟而不是机器日期。
     * 机器日期一旦越过 2026-11-22，用 {@code LocalDate.now()} 会让金标准多出一行过期说明。
     */
    @Test
    void staleness_note_follows_the_injected_clock() {
        EastmoneyTestSupport.exec(
                db.session(), "update company_pledges set fetched_at = '2026-11-22 09:00:00'");
        assertThat(notes(pledgesAt("2026-11-22T12:00:00"))).noneMatch(note -> note.contains("可能未更新"));

        EastmoneyTestSupport.exec(
                db.session(), "update company_pledges set fetched_at = '2026-11-23 09:00:00'");
        assertThat(notes(pledgesAt("2026-11-23T12:00:00"))).contains("最新一期距今天31天，可能未更新");
    }

    private ToolResult pledgesAt(String localDateTime) {
        Clock clock =
                Clock.fixed(
                        LocalDateTime.parse(localDateTime)
                                .atZone(ZoneId.systemDefault())
                                .toInstant(),
                        ZoneId.systemDefault());
        PledgeAdapter pinned =
                new PledgeAdapter(
                        EastmoneyTestSupport.cacheStore(url),
                        db.session().getMapper(StockMapper.class),
                        EastmoneyTestSupport.offline(),
                        "http://127.0.0.1:1",
                        clock);
        return pinned.pledges("000858", 3);
    }

    @SuppressWarnings("unchecked")
    private static List<String> notes(ToolResult result) {
        assertThat(result.ok()).isTrue();
        return (List<String>) result.data().get("notes");
    }
}

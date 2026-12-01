package com.investmentresearch.core.datasource;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DataSourceCatalogTest {
    @Test
    void ids_are_unique_and_license_is_a_known_value() {
        Set<String> ids = new HashSet<>();
        for (DataSourceSpec spec : DataSourceCatalog.all()) {
            assertThat(ids.add(spec.id())).as(spec.id()).isTrue();
            assertThat(spec.license())
                    .isIn(
                            DataSourceCatalog.NEEDS_AGREEMENT,
                            DataSourceCatalog.UNKNOWN,
                            DataSourceCatalog.INTERNAL);
            assertThat(spec.name()).isNotBlank();
            assertThat(spec.data()).isNotBlank();
            assertThat(spec.endpoint()).isNotBlank();
            assertThat(spec.refresh()).isNotBlank();
            assertThat(spec.delay()).isNotBlank();
            if (spec.upstream()) {
                assertThat(spec.urlMarkers()).as(spec.id()).isNotEmpty();
            }
        }
        assertThat(DataSourceCatalog.upstreamIds()).contains("sina-quote", "cls-news", "cctv-xinwen", "legulegu-breadth");
    }

    @Test
    void urls_map_to_the_host_that_actually_serves_them() {
        assertThat(DataSourceCatalog.matchUrl("https://hq.sinajs.cn/list=sh000001").orElseThrow().id())
                .isEqualTo("sina-quote");
        assertThat(DataSourceCatalog.matchUrl(
                                "https://quotes.sina.cn/cn/api/openapi.php/CompanyFinanceService.getFinanceReport2022?paperCode=sh600519")
                        .orElseThrow()
                        .id())
                .isEqualTo("sina-finance");
        assertThat(DataSourceCatalog.matchUrl("https://vip.stock.finance.sina.com.cn/quotes_service/api/json_v2.php/Market_Center.getHQNodeData?page=1")
                        .orElseThrow()
                        .id())
                .isEqualTo("sina-spot");
        assertThat(DataSourceCatalog.matchUrl("https://push2his.eastmoney.com/api/qt/stock/kline/get?secid=1.600519")
                        .orElseThrow()
                        .id())
                .isEqualTo("eastmoney-kline");
        assertThat(DataSourceCatalog.matchUrl("https://push2ex.eastmoney.com/getTopicZTPool?date=20261201")
                        .orElseThrow()
                        .id())
                .isEqualTo("eastmoney-limitup");
        assertThat(DataSourceCatalog.matchUrl("https://datacenter-web.eastmoney.com/api/data/v1/get?reportName=RPT_F10")
                        .orElseThrow()
                        .id())
                .isEqualTo("eastmoney-datacenter");
        assertThat(DataSourceCatalog.matchUrl("https://web.ifzq.gtimg.cn/appstock/app/usfqkline/get?param=usDJI")
                        .orElseThrow()
                        .id())
                .isEqualTo("tencent-kline");
        assertThat(DataSourceCatalog.matchUrl("https://www.cls.cn/v1/roll/get_roll_list?rn=20").orElseThrow().id())
                .isEqualTo("cls-news");
        assertThat(DataSourceCatalog.matchUrl("https://legulegu.com/stockdata/market-activity").orElseThrow().id())
                .isEqualTo("legulegu-breadth");
        assertThat(DataSourceCatalog.matchUrl("https://tv.cctv.com/lm/xwlb/day/20261201.shtml").orElseThrow().id())
                .isEqualTo("cctv-xinwen");
        assertThat(DataSourceCatalog.matchUrl("https://api.deepseek.com/v1/tools/search").orElseThrow().id())
                .isEqualTo("deepseek-search");
        assertThat(DataSourceCatalog.matchUrl("https://api.deepseek.com/chat/completions")).isEmpty();
        assertThat(DataSourceCatalog.matchUrl("http://127.0.0.1:8080/local")).isEmpty();
    }

    @Test
    void citations_carry_the_vendor_and_a_delay() {
        Attribution finance = DataSourceCatalog.attribution("finance:605499:2026-06-30");
        assertThat(finance.provider()).isEqualTo("新浪财经");
        assertThat(finance.delay()).contains("7 天");
        assertThat(finance.license()).isEqualTo(DataSourceCatalog.NEEDS_AGREEMENT);

        assertThat(DataSourceCatalog.attribution("finance_history:600519:5y").sourceId()).isEqualTo("sina-finance");
        assertThat(DataSourceCatalog.attribution("market:trend:2026-12-01").provider()).isEqualTo("腾讯证券");
        assertThat(DataSourceCatalog.attribution("market:index:20261201150000").provider()).isEqualTo("新浪财经");
        assertThat(DataSourceCatalog.attribution("market:breadth:20261201").provider()).isEqualTo("乐咕乐股");
        assertThat(DataSourceCatalog.attribution("news:cctv:20261201").provider()).isEqualTo("央视网");
        assertThat(DataSourceCatalog.attribution("news:cls:20261201120000").provider()).isEqualTo("财联社");
        assertThat(DataSourceCatalog.attribution("profile:600519").delay()).contains("30 天");
        assertThat(DataSourceCatalog.attribution("peers:000858:2026-06-30").delay()).contains("6 小时");
        assertThat(DataSourceCatalog.attribution("research:600519").sourceId()).isEqualTo("eastmoney-datacenter");
        assertThat(DataSourceCatalog.attribution("research:2026-10-30").sourceId()).isEqualTo("internal-judgment");
        assertThat(DataSourceCatalog.attribution("research-notes:600519").sourceId()).isEqualTo("eastmoney-datacenter");
        assertThat(DataSourceCatalog.attribution("review:benchmark:2026-10-30").provider()).contains("腾讯证券");
        assertThat(DataSourceCatalog.attribution("review:2026-10-30").sourceId()).isEqualTo("internal-review");
        assertThat(DataSourceCatalog.attribution("web:abc:1").provider()).isEqualTo("网页搜索");
        assertThat(DataSourceCatalog.attribution("memory:600519:f1").license()).isEqualTo(DataSourceCatalog.INTERNAL);
        assertThat(DataSourceCatalog.attribution("fin_income:605499").known()).isFalse();
        assertThat(DataSourceCatalog.attribution("").known()).isFalse();
    }

    @Test
    void owner_checklist_names_every_upstream() throws Exception {
        Path doc = Path.of("..", "docs", "DATA_SOURCES.md");
        if (!Files.isRegularFile(doc)) {
            doc = Path.of("docs", "DATA_SOURCES.md");
        }
        String text = Files.readString(doc);
        assertThat(text).contains(DataSourceCatalog.NOTICE);
        for (String id : DataSourceCatalog.upstreamIds()) {
            assertThat(text).as(id).contains(id);
        }
        assertThat(text).contains("push2his.eastmoney.com").contains("Crawl-delay");
        Path page = doc.getParent().getParent().resolve("frontend").resolve("index.html");
        assertThat(Files.readString(page)).contains(DataSourceCatalog.NOTICE);
    }

    @Test
    void page_catalog_keeps_citation_rules() {
        List<java.util.Map<String, Object>> rows = DataSourceCatalog.pageCatalog();
        assertThat(rows).hasSize(DataSourceCatalog.all().size());
        assertThat(rows)
                .anySatisfy(
                        row -> {
                            assertThat(row.get("id")).isEqualTo("legulegu-breadth");
                            assertThat(row.get("min_interval_ms")).isEqualTo(1000);
                        });
    }
}

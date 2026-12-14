package com.investmentresearch.data.adapter.eastmoney;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.investmentresearch.core.domain.screen.ScreenQuote;
import com.investmentresearch.data.upstream.RestClientUpstreamClient;
import com.investmentresearch.data.upstream.UpstreamException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ScreenMarketSourceTest {
    private static final String CLIST_PATH = "/api/qt/clist/get";
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    /** 次日 10:00（北京时间）：f124 缺失时的退化日期与 2026-11-09 区分开。 */
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-11-10T02:00:00Z"), SHANGHAI);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private WireMockServer server;

    @BeforeEach
    void setUp() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    @Test
    void pages_until_total_is_reached_and_stops_at_the_page_cap() throws Exception {
        stubPage(1, body(300, rows(1, 100)));
        stubPage(2, body(300, rows(101, 100)));
        stubPage(3, body(300, rows(201, 100)));

        List<ScreenQuote> quotes = source().fetchAll();

        assertThat(quotes).hasSize(300);
        // 末页已满，但 3 页就是 total 推出的上限：不能再请求第 4 页
        server.verify(0, getRequestedFor(urlPathEqualTo(CLIST_PATH)).withQueryParam("pn", equalTo("4")));
        verifyPageRequests(2);
        verifyPageRequests(3);
        server.verify(
                getRequestedFor(urlPathEqualTo(CLIST_PATH))
                        .withQueryParam("pn", equalTo("1"))
                        .withQueryParam("pz", equalTo("100"))
                        .withQueryParam("fid", equalTo("f12"))
                        .withQueryParam("fs", equalTo(ScreenMarketSource.FS))
                        .withQueryParam("fields", equalTo(ScreenMarketSource.FIELDS)));
    }

    @Test
    void parses_amounts_caps_and_trade_date_from_f124() throws Exception {
        Map<String, Object> row = row("600600");
        row.put("f2", 12.5);
        row.put("f3", -1.2);
        row.put("f6", 1_000_000_000L);
        row.put("f8", 3.4);
        row.put("f9", 15.6);
        row.put("f14", "青岛啤酒");
        row.put("f20", 50_000_000_000L);
        row.put("f23", 2.3);
        row.put("f100", "啤酒");
        row.put("f124", 1794211920L);
        stubPage(1, body(1, List.of(row)));

        ScreenQuote quote = source().fetchAll().get(0);

        assertThat(quote.code()).isEqualTo("600600");
        assertThat(quote.name()).isEqualTo("青岛啤酒");
        assertThat(quote.industry()).isEqualTo("啤酒");
        assertThat(quote.price()).isEqualTo(12.5);
        assertThat(quote.chgPct()).isEqualTo(-1.2);
        assertThat(quote.amountYi()).isEqualTo(10.0);
        assertThat(quote.turnover()).isEqualTo(3.4);
        assertThat(quote.pe()).isEqualTo(15.6);
        assertThat(quote.pb()).isEqualTo(2.3);
        assertThat(quote.totalCapYi()).isEqualTo(500.0);
        assertThat(quote.tradeDate()).isEqualTo("2026-11-09");
    }

    @Test
    void dash_values_become_null_and_row_is_kept() throws Exception {
        Map<String, Object> row = row("000001");
        row.put("f2", "-");
        row.put("f6", "");
        row.put("f9", "-");
        row.put("f20", "-");
        row.put("f100", "-");
        stubPage(1, body(1, List.of(row)));

        List<ScreenQuote> quotes = source().fetchAll();

        assertThat(quotes).hasSize(1);
        ScreenQuote quote = quotes.get(0);
        assertThat(quote.code()).isEqualTo("000001");
        assertThat(quote.price()).isNull();
        assertThat(quote.amountYi()).isNull();
        assertThat(quote.pe()).isNull();
        assertThat(quote.totalCapYi()).isNull();
        assertThat(quote.industry()).isNull();
        // 其他字段照常解析
        assertThat(quote.chgPct()).isEqualTo(1.0);
        assertThat(quote.turnover()).isEqualTo(1.0);
        assertThat(quote.pb()).isEqualTo(1.0);
    }

    @Test
    void broken_page_throws_instead_of_returning_partial_list() throws Exception {
        stubPage(1, body(150, rows(1, 100)));
        stubPage(2, "{\"data\": null}");

        assertThatThrownBy(() -> source().fetchAll()).isInstanceOf(UpstreamException.class);
    }

    @Test
    void short_page_before_total_throws_instead_of_partial_list() throws Exception {
        stubPage(1, body(250, rows(1, 100)));
        stubPage(2, body(250, rows(101, 40)));

        assertThatThrownBy(() -> source().fetchAll()).isInstanceOf(UpstreamException.class);
    }

    @Test
    void differing_total_on_a_later_page_throws() throws Exception {
        stubPage(1, body(250, rows(1, 100)));
        stubPage(2, body(200, rows(101, 100)));
        // 旧实现会忽略第 2 页的 total，靠第 3 页结束并返回 250 行；这里必须因 total 漂移而抛
        stubPage(3, body(200, rows(201, 50)));

        assertThatThrownBy(() -> source().fetchAll()).isInstanceOf(UpstreamException.class);
    }

    @Test
    void rows_without_a_code_are_skipped_without_failing_the_total_check() throws Exception {
        stubPage(1, body(2, List.of(row("600600"), row(""))));

        List<ScreenQuote> quotes = source().fetchAll();

        assertThat(quotes).hasSize(1);
        assertThat(quotes.get(0).code()).isEqualTo("600600");
    }

    @Test
    void missing_f124_falls_back_to_the_injected_clock() throws Exception {
        Map<String, Object> row = row("000001");
        row.remove("f124");
        stubPage(1, body(1, List.of(row)));

        assertThat(source().fetchAll().get(0).tradeDate()).isEqualTo("2026-11-10");
    }

    private ScreenMarketSource source() {
        return new ScreenMarketSource(
                RestClientUpstreamClient.allowingLoopback(), server.baseUrl() + CLIST_PATH, CLOCK);
    }

    private void stubPage(int page, String body) {
        server.stubFor(
                get(urlPathEqualTo(CLIST_PATH))
                        .withQueryParam("pn", equalTo(String.valueOf(page)))
                        .willReturn(
                                aResponse()
                                        .withStatus(200)
                                        .withHeader("Content-Type", "application/json; charset=UTF-8")
                                        .withBody(body)));
    }

    private void verifyPageRequests(int page) {
        server.verify(
                1,
                getRequestedFor(urlPathEqualTo(CLIST_PATH))
                        .withQueryParam("pn", equalTo(String.valueOf(page))));
    }

    private static String body(int total, List<Map<String, Object>> diff)
            throws JsonProcessingException {
        return MAPPER.writeValueAsString(
                Map.of("rc", 0, "data", Map.of("total", total, "diff", diff)));
    }

    private static List<Map<String, Object>> rows(int first, int count) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            rows.add(row(String.format("%06d", first + index)));
        }
        return rows;
    }

    private static Map<String, Object> row(String code) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("f2", 10.0);
        row.put("f3", 1.0);
        row.put("f6", 100_000_000L);
        row.put("f8", 1.0);
        row.put("f9", 10.0);
        row.put("f12", code);
        row.put("f14", "股票" + code);
        row.put("f20", 10_000_000_000L);
        row.put("f23", 1.0);
        row.put("f100", "行业");
        row.put("f124", 1794211920L);
        return row;
    }
}

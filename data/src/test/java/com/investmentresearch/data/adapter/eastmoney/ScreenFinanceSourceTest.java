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
import com.investmentresearch.core.domain.screen.ScreenFinance;
import com.investmentresearch.data.upstream.RestClientUpstreamClient;
import com.investmentresearch.data.upstream.UpstreamException;
import java.lang.reflect.Modifier;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ScreenFinanceSourceTest {
    private static final String PATH = "/api/data/v1/get";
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
    void report_periods_at_2026_11_09_are_4_quarters_plus_4_annuals_deduped() throws Exception {
        // Task 7 的 ScreenDataSync 在 data.sync 包，必须是 public 才能调用
        assertThat(
                        Modifier.isPublic(
                                ScreenFinanceSource.class
                                        .getMethod("reportPeriods", LocalDate.class)
                                        .getModifiers()))
                .isTrue();
        assertThat(ScreenFinanceSource.reportPeriods(LocalDate.of(2026, 11, 9)))
                .containsExactly(
                        "2026-09-30",
                        "2026-06-30",
                        "2026-03-31",
                        "2025-12-31",
                        "2024-12-31",
                        "2023-12-31",
                        "2022-12-31");
    }

    @Test
    void fetch_pages_result_and_keeps_only_a_share_rows() throws Exception {
        Map<String, Object> row = row("600600", "A股");
        row.put("BASIC_EPS", 0.5);
        row.put("TOTAL_OPERATE_INCOME", "1234567890");
        row.put("PARENT_NETPROFIT", -1234.5);
        row.put("WEIGHTAVG_ROE", 8.07);
        row.put("YSTZ", "12.34");
        row.put("SJLTZ", "-5.6");
        row.put("MGJYXJJE", 14.59);
        row.put("XSMLL", 30.0);
        row.put("UPDATE_DATE", "2026-10-30 00:00:00");
        // B 股与非法代码都要跳过，A 股行保留
        stubPage(
                1,
                body(
                        2,
                        List.of(
                                row,
                                row("600601", "B股"),
                                row("60060", "A股"))));
        stubPage(2, body(2, List.of(row("000001", "A股"))));

        List<ScreenFinance> rows = source().fetch("2026-09-30");

        assertThat(rows).extracting(ScreenFinance::code).containsExactly("000001", "600600");
        ScreenFinance parsed = rows.get(1);
        assertThat(parsed.reportDate()).isEqualTo("2026-09-30");
        assertThat(parsed.eps()).isEqualTo(0.5);
        assertThat(parsed.revenue()).isEqualTo(1_234_567_890.0);
        assertThat(parsed.netProfit()).isEqualTo(-1234.5);
        assertThat(parsed.roe()).isEqualTo(8.07);
        assertThat(parsed.grossMargin()).isEqualTo(30.0);
        assertThat(parsed.revenueYoy()).isEqualTo(12.34);
        assertThat(parsed.profitYoy()).isEqualTo(-5.6);
        assertThat(parsed.ocfPerShare()).isEqualTo(14.59);
        assertThat(parsed.updateDate()).isEqualTo("2026-10-30 00:00:00");

        server.verify(
                getRequestedFor(urlPathEqualTo(PATH))
                        .withQueryParam("reportName", equalTo("RPT_LICO_FN_CPD"))
                        .withQueryParam("filter", equalTo("(REPORTDATE='2026-09-30')"))
                        .withQueryParam("pageNumber", equalTo("1"))
                        .withQueryParam("pageSize", equalTo("500")));
        server.verify(
                1,
                getRequestedFor(urlPathEqualTo(PATH))
                        .withQueryParam("pageNumber", equalTo("2")));
        // pages=2：不能越界请求第 3 页
        server.verify(
                0,
                getRequestedFor(urlPathEqualTo(PATH))
                        .withQueryParam("pageNumber", equalTo("3")));
    }

    @Test
    void duplicate_code_keeps_latest_update_date() throws Exception {
        Map<String, Object> older = row("600600", "A股");
        older.put("BASIC_EPS", 0.1);
        older.put("UPDATE_DATE", "2026-10-30 00:00:00");
        Map<String, Object> newer = row("600600", "A股");
        newer.put("BASIC_EPS", 0.2);
        newer.put("UPDATE_DATE", "2026-10-31 00:00:00");
        Map<String, Object> noDate = row("600600", "A股");
        noDate.put("BASIC_EPS", 0.3);
        noDate.remove("UPDATE_DATE");
        Map<String, Object> sameDate = row("600600", "A股");
        sameDate.put("BASIC_EPS", 0.4);
        sameDate.put("UPDATE_DATE", "2026-10-31 00:00:00");
        stubPage(1, body(1, List.of(older, newer, noDate, sameDate)));

        List<ScreenFinance> rows = source().fetch("2026-09-30");

        // 无日期的行输给有日期的；日期相同保留先出现的一行
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).eps()).isEqualTo(0.2);
    }

    @Test
    void null_and_text_values_are_parsed_like_the_spec() throws Exception {
        Map<String, Object> row = row("600600", "A股");
        row.put("BASIC_EPS", "");
        row.put("TOTAL_OPERATE_INCOME", null);
        row.put("PARENT_NETPROFIT", "-");
        row.put("WEIGHTAVG_ROE", 8.07);
        row.put("YSTZ", "abc");
        row.put("SJLTZ", null);
        row.put("MGJYXJJE", 14.59);
        row.put("XSMLL", "-");
        row.put("UPDATE_DATE", "-");
        stubPage(1, body(1, List.of(row)));

        ScreenFinance parsed = source().fetch("2026-09-30").get(0);

        assertThat(parsed.roe()).isEqualTo(8.07);
        assertThat(parsed.ocfPerShare()).isEqualTo(14.59);
        assertThat(parsed.grossMargin()).isNull();
        assertThat(parsed.eps()).isNull();
        assertThat(parsed.revenue()).isNull();
        assertThat(parsed.netProfit()).isNull();
        assertThat(parsed.revenueYoy()).isNull();
        assertThat(parsed.profitYoy()).isNull();
        assertThat(parsed.updateDate()).isNull();
    }

    @Test
    void success_false_throws_instead_of_empty_period() {
        stubPage(1, "{\"success\":false,\"result\":null}");

        assertThatThrownBy(() -> source().fetch("2026-09-30"))
                .isInstanceOf(UpstreamException.class);
    }

    @Test
    void malformed_root_result_or_data_throws() {
        assertFetchThrows("[]");
        assertFetchThrows("{\"success\":true,\"result\":\"x\"}");
        assertFetchThrows("{\"success\":true,\"result\":{\"pages\":1,\"data\":{}}}");
        // pages 存在但解析不了不能悄悄退化成 1 页
        assertFetchThrows("{\"success\":true,\"result\":{\"pages\":\"abc\",\"data\":[]}}");
    }

    @Test
    void pages_as_numeric_string_paginates() throws Exception {
        stubPage(1, body("2", List.of(row("600600", "A股"))));
        stubPage(2, body("2", List.of(row("000001", "A股"))));

        List<ScreenFinance> rows = source().fetch("2026-09-30");

        assertThat(rows).extracting(ScreenFinance::code).containsExactly("000001", "600600");
        server.verify(
                1,
                getRequestedFor(urlPathEqualTo(PATH))
                        .withQueryParam("pageNumber", equalTo("2")));
    }

    private ScreenFinanceSource source() {
        return new ScreenFinanceSource(RestClientUpstreamClient.allowingLoopback(), server.baseUrl() + PATH);
    }

    private void stubPage(int page, String body) {
        server.stubFor(
                get(urlPathEqualTo(PATH))
                        .withQueryParam("pageNumber", equalTo(String.valueOf(page)))
                        .willReturn(
                                aResponse()
                                        .withStatus(200)
                                        .withHeader("Content-Type", "application/json; charset=UTF-8")
                                        .withBody(body)));
    }

    private void assertFetchThrows(String body) {
        server.resetAll();
        stubPage(1, body);
        assertThatThrownBy(() -> source().fetch("2026-09-30"))
                .isInstanceOf(UpstreamException.class);
    }

    private static String body(Object pages, List<Map<String, Object>> data)
            throws JsonProcessingException {
        return MAPPER.writeValueAsString(
                Map.of("success", true, "result", Map.of("pages", pages, "data", data)));
    }

    private static Map<String, Object> row(String code, String securityType) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("SECURITY_CODE", code);
        row.put("SECURITY_TYPE", securityType);
        row.put("REPORTDATE", "2026-09-30 00:00:00");
        row.put("BASIC_EPS", 1.0);
        row.put("TOTAL_OPERATE_INCOME", 1000.0);
        row.put("PARENT_NETPROFIT", 100.0);
        row.put("WEIGHTAVG_ROE", 5.0);
        row.put("YSTZ", 1.0);
        row.put("SJLTZ", 1.0);
        row.put("MGJYXJJE", 1.0);
        row.put("XSMLL", 10.0);
        row.put("UPDATE_DATE", "2026-10-30 00:00:00");
        return row;
    }
}

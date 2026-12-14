package com.investmentresearch.data.adapter.eastmoney;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investmentresearch.core.domain.screen.ScreenFinance;
import com.investmentresearch.data.upstream.UpstreamClient;
import com.investmentresearch.data.upstream.UpstreamException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 单一报告期的业绩报表（东财 datacenter {@code RPT_LICO_FN_CPD}）：按 {@code result.pages} 逐页抓取，
 * 只保留 A 股且代码为 6 位数字的行，同一代码多行时取 {@code UPDATE_DATE} 最新的一行。
 * 结构异常或 {@code success:false} 抛 {@link UpstreamException}，不返回半张表；
 * 声明页数抓完、遇空页或缺失 {@code result}/{@code data}（且 success 为真或缺失）即结束。
 */
@Component
public class ScreenFinanceSource {
    static final int PAGE_SIZE = 500;
    static final String COLUMNS =
            "SECURITY_CODE,SECURITY_TYPE,REPORTDATE,BASIC_EPS,TOTAL_OPERATE_INCOME,"
                    + "PARENT_NETPROFIT,WEIGHTAVG_ROE,YSTZ,SJLTZ,MGJYXJJE,XSMLL,UPDATE_DATE";
    private static final Pattern CODE = Pattern.compile("\\d{6}");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final UpstreamClient client;
    private final String endpoint;

    /** 测试直接传 endpoint；Spring 装配时 endpoint 由 {@code @Value} 注入。 */
    @Autowired
    public ScreenFinanceSource(
            UpstreamClient client,
            @Value("${app.screen.finance-url:https://datacenter-web.eastmoney.com/api/data/v1/get}")
                    String endpoint) {
        this.client = client;
        this.endpoint = endpoint;
    }

    public List<ScreenFinance> fetch(String reportDate) {
        Map<String, ScreenFinance> byCode = new HashMap<>();
        int pages = 1;
        for (int page = 1; page <= pages; page++) {
            String url = url(page, reportDate);
            // 传输层失败（含 HTTP 5xx）原样上抛，不能被下面 JSON 解析的 catch 重包成 status 0
            String body = client.get(url, Map.of());
            JsonNode root;
            try {
                root = MAPPER.readTree(body);
            } catch (JsonProcessingException | RuntimeException error) {
                // WAF/HTML/截断响应都不是“空期”，按上游失败处理
                throw new UpstreamException(0, url, error);
            }
            if (root == null || !root.isObject()) {
                throw new UpstreamException(0, url);
            }
            JsonNode success = root.get("success");
            // success:false（或非布尔值）是上游报错，不能伪装成空报告期
            if (success != null
                    && !success.isNull()
                    && !(success.isBoolean() && success.booleanValue())) {
                throw new UpstreamException(0, url);
            }
            JsonNode result = root.get("result");
            if (result == null || result.isNull()) {
                break;
            }
            if (!result.isObject()) {
                throw new UpstreamException(0, url);
            }
            if (page == 1) {
                pages = pages(result.get("pages"), url);
            }
            JsonNode data = result.get("data");
            if (data == null || data.isNull()) {
                break;
            }
            if (!data.isArray()) {
                throw new UpstreamException(0, url);
            }
            if (data.isEmpty()) {
                break;
            }
            for (JsonNode item : data) {
                ScreenFinance row = parse(item);
                if (row != null) {
                    byCode.merge(
                            row.code(),
                            row,
                            (old, candidate) ->
                                    newer(candidate, old) ? candidate : old);
                }
            }
        }
        List<ScreenFinance> rows = new ArrayList<>(byCode.values());
        rows.sort(Comparator.comparing(ScreenFinance::code));
        return rows;
    }

    /** 最新已结束季度末向前 4 个季度末 + 前 4 个年报期，按时间倒序去重。 */
    public static List<String> reportPeriods(LocalDate today) {
        YearMonth quarter =
                YearMonth.of(today.getYear(), ((today.getMonthValue() - 1) / 3 + 1) * 3);
        if (quarter.atEndOfMonth().isAfter(today)) {
            quarter = quarter.minusMonths(3);
        }
        Set<String> periods = new LinkedHashSet<>();
        for (int index = 0; index < 4; index++) {
            // 必须由 YearMonth 重新取月末：逐月减 3 会从 30 日减出 03-30
            periods.add(quarter.minusMonths(3L * index).atEndOfMonth().toString());
        }
        for (int year = today.getYear() - 1; year >= today.getYear() - 4; year--) {
            periods.add(year + "-12-31");
        }
        return List.copyOf(periods);
    }

    private String url(int page, String reportDate) {
        return endpoint
                + "?reportName=RPT_LICO_FN_CPD&columns="
                + COLUMNS
                + "&filter="
                + encode("(REPORTDATE='" + reportDate + "')")
                + "&pageNumber="
                + page
                + "&pageSize="
                + PAGE_SIZE
                + "&sortColumns=SECURITY_CODE&sortTypes=1";
    }

    /** 缺失 pages 视为 1 页；数字或数字字符串均可，存在但解析不了按上游失败。 */
    private static int pages(JsonNode node, String url) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return 1;
        }
        if (node.isNumber()) {
            return Math.max(1, node.asInt());
        }
        try {
            return Math.max(1, Integer.parseInt(node.asText("").trim()));
        } catch (NumberFormatException error) {
            throw new UpstreamException(0, url, error);
        }
    }

    private static ScreenFinance parse(JsonNode item) {
        if (!"A股".equals(item.path("SECURITY_TYPE").asText(""))) {
            return null;
        }
        String code = item.path("SECURITY_CODE").asText("").trim();
        if (!CODE.matcher(code).matches()) {
            return null;
        }
        String rawDate = item.path("REPORTDATE").asText("");
        String reportDate = rawDate.length() > 10 ? rawDate.substring(0, 10) : rawDate;
        if (reportDate.isBlank()) {
            return null;
        }
        return new ScreenFinance(
                code,
                reportDate,
                number(item.get("BASIC_EPS")),
                number(item.get("TOTAL_OPERATE_INCOME")),
                number(item.get("PARENT_NETPROFIT")),
                number(item.get("WEIGHTAVG_ROE")),
                number(item.get("XSMLL")),
                number(item.get("YSTZ")),
                number(item.get("SJLTZ")),
                number(item.get("MGJYXJJE")),
                text(item.get("UPDATE_DATE")));
    }

    /** 缺失、空串与东财的 {@code "-"} 都按缺失处理。 */
    private static Double number(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asDouble();
        }
        String value = node.asText("").trim();
        if (value.isEmpty() || "-".equals(value)) {
            return null;
        }
        try {
            return Double.valueOf(value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        String value = node.asText("").trim();
        return value.isEmpty() || "-".equals(value) ? null : value;
    }

    /** 日期字符串比较即可；无日期行输给有日期行，日期相同保留先出现的一行。 */
    private static boolean newer(ScreenFinance candidate, ScreenFinance current) {
        if (candidate.updateDate() == null) {
            return false;
        }
        return current.updateDate() == null
                || candidate.updateDate().compareTo(current.updateDate()) > 0;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}

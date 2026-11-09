package com.investmentresearch.data.adapter.eastmoney;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investmentresearch.core.domain.screen.ScreenQuote;
import com.investmentresearch.data.upstream.UpstreamClient;
import com.investmentresearch.data.upstream.UpstreamException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 全市场收盘行情快照：东财 clist 一页 100 条，页数由首页 total 推出；
 * 空页/不足一页也作为兜底终点。任一页结构异常、total 中途漂移或最终行数不足 total
 * 都抛 {@link UpstreamException}，绝不返回半张表。
 */
@Component
public class ScreenMarketSource {
    static final int PAGE_SIZE = 100;
    static final String FS = "m:0+t:6,m:0+t:80,m:1+t:2,m:1+t:23";
    static final String FIELDS = "f2,f3,f6,f8,f9,f12,f14,f20,f23,f100,f124";
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Logger LOG = LoggerFactory.getLogger(ScreenMarketSource.class);

    private final UpstreamClient client;
    private final String endpoint;
    private final Clock clock;

    @Autowired
    public ScreenMarketSource(
            UpstreamClient client,
            @Value("${app.screen.quote-url:https://push2.eastmoney.com/api/qt/clist/get}")
                    String endpoint) {
        this(client, endpoint, Clock.system(SHANGHAI));
    }

    ScreenMarketSource(UpstreamClient client, String endpoint, Clock clock) {
        this.client = client;
        this.endpoint = endpoint;
        this.clock = clock;
    }

    public List<ScreenQuote> fetchAll() {
        List<ScreenQuote> quotes = new ArrayList<>();
        long maxEpoch = 0;
        long total = -1;
        int served = 0;
        int pages = Integer.MAX_VALUE;
        for (int page = 1; page <= pages; page++) {
            JsonNode data = fetchPage(page);
            JsonNode diff = data.path("diff");
            // total 只在存在时作为信号：首页用它推页数，后续页用它发现中途漂移
            long pageTotal = data.path("total").isNumber() ? data.path("total").asLong() : -1;
            if (page == 1 && pageTotal >= 0) {
                total = pageTotal;
                pages = (int) ((total + PAGE_SIZE - 1) / PAGE_SIZE);
            } else if (total >= 0 && pageTotal >= 0 && pageTotal != total) {
                throw new UpstreamException(0, endpoint);
            }
            if (diff.isEmpty()) {
                break;
            }
            // total 数的是上游返回的行，含随后被跳过的空代码行
            served += diff.size();
            for (JsonNode item : diff) {
                String code = item.path("f12").asText("").trim();
                if (code.isEmpty()) {
                    continue;
                }
                long epoch = item.path("f124").asLong(0);
                if (epoch > maxEpoch) {
                    maxEpoch = epoch;
                }
                quotes.add(parse(item, code));
            }
            if (diff.size() < PAGE_SIZE) {
                break;
            }
        }
        // 中途空页/短页提前收尾时，行数不足 total 说明上游截断，必须整批失败
        if (total >= 0 && served < total) {
            throw new UpstreamException(0, endpoint);
        }

        // trade_date 取整批 f124 的最大值：节假日同步时它是上一交易日，不会标成今天
        String tradeDate = tradeDate(maxEpoch);
        List<ScreenQuote> dated = new ArrayList<>(quotes.size());
        for (ScreenQuote quote : quotes) {
            dated.add(
                    new ScreenQuote(
                            quote.code(),
                            quote.name(),
                            quote.industry(),
                            quote.price(),
                            quote.chgPct(),
                            quote.amountYi(),
                            quote.turnover(),
                            quote.pe(),
                            quote.pb(),
                            quote.totalCapYi(),
                            tradeDate));
        }
        return dated;
    }

    private JsonNode fetchPage(int page) {
        String url =
                endpoint
                        + "?pn="
                        + page
                        + "&pz="
                        + PAGE_SIZE
                        + "&po=1&np=1&fltt=2&invt=2&fid=f12"
                        + "&fs="
                        + encode(FS)
                        + "&fields="
                        + encode(FIELDS);
        String body = client.get(url, Map.of());
        JsonNode root;
        try {
            root = MAPPER.readTree(body);
        } catch (JsonProcessingException | RuntimeException error) {
            // WAF/HTML/截断响应都不是“空页”，必须按上游失败处理
            throw new UpstreamException(0, url, error);
        }
        JsonNode data = root == null ? null : root.get("data");
        if (root == null
                || !root.isObject()
                || data == null
                || !data.isObject()
                || !data.path("diff").isArray()) {
            throw new UpstreamException(0, url);
        }
        return data;
    }

    private static ScreenQuote parse(JsonNode item, String code) {
        return new ScreenQuote(
                code,
                item.path("f14").asText("").trim(),
                text(item.get("f100")),
                number(item.get("f2")),
                number(item.get("f3")),
                yi(number(item.get("f6"))),
                number(item.get("f8")),
                number(item.get("f9")),
                number(item.get("f23")),
                yi(number(item.get("f20"))),
                null);
    }

    /** 缺失、空串与东财的 {@code "-"} 都按缺失处理，行本身仍保留。 */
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

    private static Double yi(Double value) {
        return value == null ? null : value / 1e8;
    }

    private String tradeDate(long maxEpoch) {
        if (maxEpoch > 0) {
            return Instant.ofEpochSecond(maxEpoch).atZone(SHANGHAI).toLocalDate().toString();
        }
        // spec 的降级口径：f124 缺失时用系统日期，节假日可能标错一天
        String fallback = LocalDate.now(clock).toString();
        LOG.warn("行情快照缺少 f124，trade_date 退化为 {}", fallback);
        return fallback;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}

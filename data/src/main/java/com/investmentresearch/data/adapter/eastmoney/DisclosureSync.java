package com.investmentresearch.data.adapter.eastmoney;

import com.fasterxml.jackson.databind.JsonNode;
import com.investmentresearch.data.persistence.FinDisclosureEntity;
import com.investmentresearch.data.persistence.FinDisclosureMapper;
import com.investmentresearch.data.upstream.UpstreamClient;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 东财预约披露日历（{@code RPT_PUBLIC_BS_APPOIN}）写入 {@code fin_disclosure}。
 * {@code FinanceAdapter} 用 {@code actual_date} 判断本地财报是不是旧报告期。
 * 上游失败只记 WARN 并冷却，不把财报工具打成失败；这时仍按 7 天缓存决定要不要重抓。
 */
@Component
public class DisclosureSync {
    static final String REPORT_NAME = "RPT_PUBLIC_BS_APPOIN";
    static final long FRESH_MILLIS = Duration.ofHours(6).toMillis();
    static final long FAILURE_COOLDOWN_MILLIS = Duration.ofMinutes(30).toMillis();
    private static final Logger LOG = LoggerFactory.getLogger(DisclosureSync.class);

    private final FinDisclosureMapper disclosureMapper;
    private final UpstreamClient upstream;
    private final String endpoint;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;
    private final ConcurrentHashMap<String, Long> nextFetchAt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> gates = new ConcurrentHashMap<>();

    @Autowired
    public DisclosureSync(
            FinDisclosureMapper disclosureMapper,
            UpstreamClient upstream,
            @Value("${app.datacenter-url:https://datacenter-web.eastmoney.com/api/data/v1/get}")
                    String endpoint,
            PlatformTransactionManager transactionManager) {
        this(disclosureMapper, upstream, endpoint, transactionManager, Clock.systemDefaultZone());
    }

    public DisclosureSync(
            FinDisclosureMapper disclosureMapper,
            UpstreamClient upstream,
            String endpoint,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.disclosureMapper = disclosureMapper;
        this.upstream = upstream;
        this.endpoint = endpoint;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** 把这家公司的披露日历补进本地表。6 小时内成功过，或 30 分钟内失败过，就不再打上游。 */
    public void ensure(String code) {
        if (code == null || code.isBlank() || !digitsOnly(code)) {
            return;
        }
        synchronized (gates.computeIfAbsent(code, key -> new Object())) {
            long now = clock.millis();
            Long next = nextFetchAt.get(code);
            if (next != null && now < next) {
                return;
            }
            try {
                List<JsonNode> rows = fetch(code);
                String fetchedAt = EastmoneySupport.timestamp(clock);
                transactionTemplate.executeWithoutResult(
                        status -> {
                            for (JsonNode row : rows) {
                                FinDisclosureEntity entity = toEntity(row, code, fetchedAt);
                                if (entity != null) {
                                    disclosureMapper.upsert(entity);
                                }
                            }
                        });
                if (rows.isEmpty()) {
                    LOG.debug("披露日历没有 {} 的记录，财报只按缓存天数刷新", code);
                }
                nextFetchAt.put(code, now + FRESH_MILLIS);
            } catch (RuntimeException error) {
                nextFetchAt.put(code, now + FAILURE_COOLDOWN_MILLIS);
                LOG.warn("披露日历刷新失败，本次不按披露日重抓财报：code={}", code, error);
            }
        }
    }

    private List<JsonNode> fetch(String code) {
        return EastmoneySupport.fetchRows(
                upstream,
                endpoint,
                REPORT_NAME,
                "(SECURITY_CODE=\"" + code + "\")",
                "-1",
                "REPORT_DATE",
                100,
                5,
                "预约披露");
    }

    private static FinDisclosureEntity toEntity(JsonNode row, String fallbackCode, String fetchedAt) {
        String period = EastmoneySupport.datePart(row.get("REPORT_DATE"));
        if (period == null) {
            return null;
        }
        String code = EastmoneySupport.text(row.get("SECURITY_CODE"));
        FinDisclosureEntity entity = new FinDisclosureEntity();
        entity.setCode(code == null || code.isBlank() ? fallbackCode : code);
        entity.setName(EastmoneySupport.text(row.get("SECURITY_NAME_ABBR")));
        entity.setReportPeriod(period);
        entity.setFirstScheduled(EastmoneySupport.datePart(row.get("FIRST_APPOINT_DATE")));
        entity.setChange1(EastmoneySupport.datePart(row.get("FIRST_CHANGE_DATE")));
        entity.setChange2(EastmoneySupport.datePart(row.get("SECOND_CHANGE_DATE")));
        entity.setChange3(EastmoneySupport.datePart(row.get("THIRD_CHANGE_DATE")));
        entity.setActualDate(EastmoneySupport.datePart(row.get("ACTUAL_PUBLISH_DATE")));
        entity.setFetchedAt(fetchedAt);
        return entity;
    }

    private static boolean digitsOnly(String code) {
        for (int i = 0; i < code.length(); i++) {
            if (!Character.isDigit(code.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}

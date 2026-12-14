package com.investmentresearch.data.adapter;

import com.investmentresearch.core.domain.StockRef;
import com.investmentresearch.core.port.CompanyDirectory;
import com.investmentresearch.data.persistence.StockEntity;
import com.investmentresearch.data.persistence.StockMapper;
import com.investmentresearch.data.sync.StockMasterSync;
import com.investmentresearch.data.upstream.UpstreamException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

/**
 * 本地 stock 表查询；表空时在首次查询内惰性抓一次全 A 列表。
 * 整表映射按 {@code count|max(refreshed_at)} 缓存在内存里，提问只打一条聚合，主表刷新后下一次查询才重装。
 */
@Repository
public class StockDirectoryAdapter implements CompanyDirectory {
    private static final Logger LOG = LoggerFactory.getLogger(StockDirectoryAdapter.class);

    static final long FAILURE_COOLDOWN_MS = 60_000;

    private final StockMapper stockMapper;
    private final StockMasterSync sync;
    private volatile long lastFailureAt;
    private volatile Snapshot snapshot;

    public StockDirectoryAdapter(StockMapper stockMapper, StockMasterSync sync) {
        this.stockMapper = stockMapper;
        this.sync = sync;
    }

    @Override
    public Optional<StockRef> byCode(String code) {
        Snapshot loaded = snapshot();
        String normalized = normalizeCode(code);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(loaded.byCode.get(normalized));
    }

    @Override
    public Optional<StockRef> byName(String name) {
        Snapshot loaded = snapshot();
        if (name == null || name.isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(loaded.byName.get(name));
    }

    @Override
    public List<StockRef> all() {
        return snapshot().stocks;
    }

    /**
     * 同一修订号返回同一份列表，QuestionRouter 靠列表身份决定要不要重建名字索引。
     * 修订号在锁内再读一次，避免刷新刚好落在两次查询之间时还拿着旧名单。
     */
    private Snapshot snapshot() {
        ensureLoaded();
        String revision = revision();
        Snapshot current = snapshot;
        if (current != null && current.revision.equals(revision)) {
            return current;
        }
        synchronized (this) {
            revision = revision();
            current = snapshot;
            if (current != null && current.revision.equals(revision)) {
                return current;
            }
            List<StockEntity> rows = stockMapper.selectList(null);
            List<StockRef> stocks = new ArrayList<>(rows.size());
            Map<String, StockRef> byCode = new HashMap<>();
            Map<String, StockRef> byName = new HashMap<>();
            for (StockEntity row : rows) {
                StockRef ref = toRef(row);
                stocks.add(ref);
                byCode.putIfAbsent(ref.code(), ref);
                if (row.getName() != null) {
                    byName.putIfAbsent(row.getName(), ref);
                }
            }
            Snapshot loaded =
                    new Snapshot(revision, List.copyOf(stocks), Map.copyOf(byCode), Map.copyOf(byName));
            snapshot = loaded;
            return loaded;
        }
    }

    private String revision() {
        String revision = stockMapper.selectRevision();
        return revision == null ? "" : revision;
    }

    /** 只加载一次；上游不可用时保持空表，让解析走“找不到”而不是把异常抛给调用方。 */
    private void ensureLoaded() {
        if (stockMapper.selectCount(null) > 0 || inFailureCooldown()) {
            return;
        }
        synchronized (this) {
            if (stockMapper.selectCount(null) > 0 || inFailureCooldown()) {
                return;
            }
            try {
                sync.refresh();
                lastFailureAt = 0;
            } catch (UpstreamException error) {
                // 上游失败保持空表；冷却 60s 后再试，避免每次解析都等一次超时。
                // 以前这里把异常吃掉，列表失败时所有公司查询会静默空转一整分钟。
                lastFailureAt = System.currentTimeMillis();
                LOG.warn(
                        "股票主表刷新失败，{} 秒内不再重试",
                        FAILURE_COOLDOWN_MS / 1000,
                        error);
            }
        }
    }

    private boolean inFailureCooldown() {
        return System.currentTimeMillis() - lastFailureAt < FAILURE_COOLDOWN_MS;
    }

    private static StockRef toRef(StockEntity row) {
        String name = row.getName();
        return new StockRef(row.getCode(), name == null || name.isEmpty() ? row.getCode() : name);
    }

    private record Snapshot(
            String revision, List<StockRef> stocks, Map<String, StockRef> byCode, Map<String, StockRef> byName) {}

    /** Mirrors {@code stock/db_service.py:normalize_stock_code}. */
    private static String normalizeCode(String code) {
        if (code == null) {
            return "";
        }
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < code.length(); i++) {
            if (Character.isDigit(code.charAt(i))) {
                digits.append(code.charAt(i));
            }
        }
        while (digits.length() > 0 && digits.length() < 6) {
            digits.insert(0, '0');
        }
        return digits.toString();
    }
}

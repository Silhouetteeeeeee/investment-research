package com.investmentresearch.data.upstream;

import com.investmentresearch.core.datasource.DataSourceCatalog;
import com.investmentresearch.core.datasource.DataSourceSpec;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/** 按注册表 id 关闭上游。空配置表示全部允许。未知 id 在启动时失败，避免拼写错误把源留在打开状态。 */
public final class DataSourcePolicy {
    private final Set<String> disabled;

    private DataSourcePolicy(Set<String> disabled) {
        this.disabled = disabled;
    }

    public static DataSourcePolicy allowAll() {
        return new DataSourcePolicy(Set.of());
    }

    public static DataSourcePolicy parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return allowAll();
        }
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String part : raw.split("[,，\\s]+")) {
            if (part.isBlank()) {
                continue;
            }
            Optional<DataSourceSpec> spec = DataSourceCatalog.find(part);
            if (spec.isEmpty() || !spec.get().upstream()) {
                throw new IllegalArgumentException(
                        "未知或不可关闭的数据源：" + part + "。可关闭的 id：" + String.join(", ", DataSourceCatalog.upstreamIds()));
            }
            ids.add(part);
        }
        return new DataSourcePolicy(Set.copyOf(ids));
    }

    public boolean blocks(String sourceId) {
        return sourceId != null && disabled.contains(sourceId);
    }
}

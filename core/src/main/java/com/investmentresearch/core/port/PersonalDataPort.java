package com.investmentresearch.core.port;

import java.util.List;
import java.util.Map;

/** 用户自己留下的内容。行情、财报等公开数据缓存不从这里进出。 */
public interface PersonalDataPort {
    List<Map<String, Object>> dailyReports(int limit);

    /**
     * 删掉研究档案、复盘判断和模拟盘流水，并把模拟账户现金退回初始金额。
     * 公开市场数据的缓存保留。返回删除或重置的行数。
     */
    int eraseAuthoredRecords();
}

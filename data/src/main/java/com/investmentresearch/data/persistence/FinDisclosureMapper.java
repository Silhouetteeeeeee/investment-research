package com.investmentresearch.data.persistence;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface FinDisclosureMapper {
    /** 照抄 {@code stock/disclosure_service.py:latest_disclosed_period}。 */
    @Select(
            "select max(report_period) from fin_disclosure "
                    + "where code = #{code} and actual_date is not null")
    String latestDisclosedPeriod(@Param("code") String code);

    /** 同一 {@code (code, report_period)} 重抓时覆盖预约日和实际披露日。 */
    @Insert(
            "insert or replace into fin_disclosure"
                    + " (code, name, report_period, first_scheduled, change_1, change_2, change_3,"
                    + " actual_date, fetched_at)"
                    + " values (#{code}, #{name}, #{reportPeriod}, #{firstScheduled},"
                    + " #{change1}, #{change2}, #{change3}, #{actualDate}, #{fetchedAt})")
    int upsert(FinDisclosureEntity row);
}

package com.investmentresearch.data.persistence;

/** {@code fin_disclosure} 的一行。复合主键 {@code (code, report_period)} 的写入走 insert or replace。 */
public class FinDisclosureEntity {
    private String code;
    private String name;
    private String reportPeriod;
    private String firstScheduled;
    private String change1;
    private String change2;
    private String change3;
    private String actualDate;
    private String fetchedAt;

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getReportPeriod() {
        return reportPeriod;
    }

    public void setReportPeriod(String reportPeriod) {
        this.reportPeriod = reportPeriod;
    }

    public String getFirstScheduled() {
        return firstScheduled;
    }

    public void setFirstScheduled(String firstScheduled) {
        this.firstScheduled = firstScheduled;
    }

    public String getChange1() {
        return change1;
    }

    public void setChange1(String change1) {
        this.change1 = change1;
    }

    public String getChange2() {
        return change2;
    }

    public void setChange2(String change2) {
        this.change2 = change2;
    }

    public String getChange3() {
        return change3;
    }

    public void setChange3(String change3) {
        this.change3 = change3;
    }

    public String getActualDate() {
        return actualDate;
    }

    public void setActualDate(String actualDate) {
        this.actualDate = actualDate;
    }

    public String getFetchedAt() {
        return fetchedAt;
    }

    public void setFetchedAt(String fetchedAt) {
        this.fetchedAt = fetchedAt;
    }
}

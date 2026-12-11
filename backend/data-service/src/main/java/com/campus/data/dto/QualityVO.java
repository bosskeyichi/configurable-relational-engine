package com.campus.data.dto;

import java.time.LocalDate;
import java.util.List;

/** 数据质量报告出参（API 契约 §3.4）。passCount/failCount 由 checks 汇总，不额外查库。 */
public class QualityVO {

    private LocalDate bizDate;
    private int passCount;
    private int failCount;
    private List<CheckItem> checks;

    public LocalDate getBizDate() { return bizDate; }
    public void setBizDate(LocalDate bizDate) { this.bizDate = bizDate; }
    public int getPassCount() { return passCount; }
    public void setPassCount(int passCount) { this.passCount = passCount; }
    public int getFailCount() { return failCount; }
    public void setFailCount(int failCount) { this.failCount = failCount; }
    public List<CheckItem> getChecks() { return checks; }
    public void setChecks(List<CheckItem> checks) { this.checks = checks; }

    /** 单项校验结果。 */
    public static class CheckItem {
        private String code;
        private String name;
        private boolean passed;
        private String actual;
        private String expected;

        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public boolean isPassed() { return passed; }
        public void setPassed(boolean passed) { this.passed = passed; }
        public String getActual() { return actual; }
        public void setActual(String actual) { this.actual = actual; }
        public String getExpected() { return expected; }
        public void setExpected(String expected) { this.expected = expected; }
    }
}

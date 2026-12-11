package com.campus.data.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 数据质量报告（数据库设计 §4.13）：每日 8 项校验结果，uk_date_code 保证同日同项唯一。
 */
@TableName("data_quality_report")
public class DataQualityReport {

    @TableId(type = IdType.AUTO)
    private Long id;
    private LocalDate bizDate;
    private String checkCode;
    private String checkName;
    private Integer passed;
    private String actual;
    private String expected;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public LocalDate getBizDate() { return bizDate; }
    public void setBizDate(LocalDate bizDate) { this.bizDate = bizDate; }
    public String getCheckCode() { return checkCode; }
    public void setCheckCode(String checkCode) { this.checkCode = checkCode; }
    public String getCheckName() { return checkName; }
    public void setCheckName(String checkName) { this.checkName = checkName; }
    public Integer getPassed() { return passed; }
    public void setPassed(Integer passed) { this.passed = passed; }
    public String getActual() { return actual; }
    public void setActual(String actual) { this.actual = actual; }
    public String getExpected() { return expected; }
    public void setExpected(String expected) { this.expected = expected; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}

package com.campus.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 画像标签明细（数据库设计 §3.3）。
 */
@TableName("portrait_tag")
public class PortraitTag {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long studentId;
    private String tagCode;
    private String tagName;
    private BigDecimal weight;
    private LocalDateTime dataAsOf;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getStudentId() {
        return studentId;
    }

    public void setStudentId(Long studentId) {
        this.studentId = studentId;
    }

    public String getTagCode() {
        return tagCode;
    }

    public void setTagCode(String tagCode) {
        this.tagCode = tagCode;
    }

    public String getTagName() {
        return tagName;
    }

    public void setTagName(String tagName) {
        this.tagName = tagName;
    }

    public BigDecimal getWeight() {
        return weight;
    }

    public void setWeight(BigDecimal weight) {
        this.weight = weight;
    }

    public LocalDateTime getDataAsOf() {
        return dataAsOf;
    }

    public void setDataAsOf(LocalDateTime dataAsOf) {
        this.dataAsOf = dataAsOf;
    }
}

package com.campus.user.dto;

import java.math.BigDecimal;

/**
 * 画像标签项（API 契约 §2.4）。
 */
public class PortraitTagVO {

    private String tagCode;
    private String tagName;
    private BigDecimal weight;

    public PortraitTagVO() {
    }

    public PortraitTagVO(String tagCode, String tagName, BigDecimal weight) {
        this.tagCode = tagCode;
        this.tagName = tagName;
        this.weight = weight;
    }

    public String getTagCode() { return tagCode; }
    public void setTagCode(String tagCode) { this.tagCode = tagCode; }
    public String getTagName() { return tagName; }
    public void setTagName(String tagName) { this.tagName = tagName; }
    public BigDecimal getWeight() { return weight; }
    public void setWeight(BigDecimal weight) { this.weight = weight; }
}

package com.campus.file.dto;

/** 签名 URL 返回体（契约 §8.2）。 */
public class UrlVO {

    private String url;
    private Integer expiresIn;

    public UrlVO() {
    }

    public UrlVO(String url, Integer expiresIn) {
        this.url = url;
        this.expiresIn = expiresIn;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public Integer getExpiresIn() {
        return expiresIn;
    }

    public void setExpiresIn(Integer expiresIn) {
        this.expiresIn = expiresIn;
    }
}

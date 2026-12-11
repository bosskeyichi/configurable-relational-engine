package com.campus.file.dto;

/**
 * 上传返回体（契约 §8.1）。
 *
 * <p>thumbUrl 可能为 null：图片无缩略图（WebP 无法解码）或非图片类型时不下发该字段，
 * 前端据此决定是否用主图代替，而不是展示破图占位。
 */
public class UploadResultVO {

    private Long fileId;
    private String fileName;
    private Long size;
    private String mimeType;
    private String url;
    private String thumbUrl;
    private Integer expiresIn;

    public Long getFileId() {
        return fileId;
    }

    public void setFileId(Long fileId) {
        this.fileId = fileId;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public Long getSize() {
        return size;
    }

    public void setSize(Long size) {
        this.size = size;
    }

    public String getMimeType() {
        return mimeType;
    }

    public void setMimeType(String mimeType) {
        this.mimeType = mimeType;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getThumbUrl() {
        return thumbUrl;
    }

    public void setThumbUrl(String thumbUrl) {
        this.thumbUrl = thumbUrl;
    }

    public Integer getExpiresIn() {
        return expiresIn;
    }

    public void setExpiresIn(Integer expiresIn) {
        this.expiresIn = expiresIn;
    }
}

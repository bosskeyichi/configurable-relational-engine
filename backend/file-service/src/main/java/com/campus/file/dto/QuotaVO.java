package com.campus.file.dto;

/** 配额返回体（契约 §8.4）。 */
public class QuotaVO {

    private long usedBytes;
    private long limitBytes;
    private int fileCount;

    public QuotaVO() {
    }

    public QuotaVO(long usedBytes, long limitBytes, int fileCount) {
        this.usedBytes = usedBytes;
        this.limitBytes = limitBytes;
        this.fileCount = fileCount;
    }

    public long getUsedBytes() {
        return usedBytes;
    }

    public void setUsedBytes(long usedBytes) {
        this.usedBytes = usedBytes;
    }

    public long getLimitBytes() {
        return limitBytes;
    }

    public void setLimitBytes(long limitBytes) {
        this.limitBytes = limitBytes;
    }

    public int getFileCount() {
        return fileCount;
    }

    public void setFileCount(int fileCount) {
        this.fileCount = fileCount;
    }
}

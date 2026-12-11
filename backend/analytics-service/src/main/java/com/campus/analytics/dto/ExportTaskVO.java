package com.campus.analytics.dto;

/**
 * 导出任务出参。
 * 同步完成时直接带 fileId/downloadUrl；异步只返回 taskId 与 pollUrl（§9.3/§9.4）。
 */
public class ExportTaskVO {

    public static final String RUNNING = "RUNNING";
    public static final String SUCCESS = "SUCCESS";
    public static final String FAILED = "FAILED";

    private String taskId;
    private String status;
    private Long fileId;
    private String fileName;
    private Long size;
    private String downloadUrl;
    private String pollUrl;
    private Long rowCount;
    private String finishedAt;
    private String message;

    public static ExportTaskVO running(String taskId) {
        ExportTaskVO vo = new ExportTaskVO();
        vo.taskId = taskId;
        vo.status = RUNNING;
        vo.pollUrl = "/api/analytics/export/" + taskId;
        return vo;
    }

    public static ExportTaskVO success(String taskId, Long fileId, String fileName, long size, long rowCount,
                                       String downloadUrl) {
        ExportTaskVO vo = new ExportTaskVO();
        vo.taskId = taskId;
        vo.status = SUCCESS;
        vo.fileId = fileId;
        vo.fileName = fileName;
        vo.size = size;
        vo.rowCount = rowCount;
        vo.downloadUrl = downloadUrl;
        return vo;
    }

    public String getTaskId() {
        return taskId;
    }

    public void setTaskId(String taskId) {
        this.taskId = taskId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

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

    public String getDownloadUrl() {
        return downloadUrl;
    }

    public void setDownloadUrl(String downloadUrl) {
        this.downloadUrl = downloadUrl;
    }

    public String getPollUrl() {
        return pollUrl;
    }

    public void setPollUrl(String pollUrl) {
        this.pollUrl = pollUrl;
    }

    public Long getRowCount() {
        return rowCount;
    }

    public void setRowCount(Long rowCount) {
        this.rowCount = rowCount;
    }

    public String getFinishedAt() {
        return finishedAt;
    }

    public void setFinishedAt(String finishedAt) {
        this.finishedAt = finishedAt;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}

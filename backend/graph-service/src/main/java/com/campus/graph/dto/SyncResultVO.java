package com.campus.graph.dto;

/**
 * 同步结果出参（docs/API契约.md §4.7）：{written:n}。
 */
public class SyncResultVO {

    private int written;
    private int edgesWritten;
    private String op;
    private String nodeType;
    private String nodeId;

    public SyncResultVO() {
    }

    public SyncResultVO(int written, int edgesWritten) {
        this.written = written;
        this.edgesWritten = edgesWritten;
    }

    public int getWritten() {
        return written;
    }

    public void setWritten(int written) {
        this.written = written;
    }

    public int getEdgesWritten() {
        return edgesWritten;
    }

    public void setEdgesWritten(int edgesWritten) {
        this.edgesWritten = edgesWritten;
    }

    public String getOp() {
        return op;
    }

    public void setOp(String op) {
        this.op = op;
    }

    public String getNodeType() {
        return nodeType;
    }

    public void setNodeType(String nodeType) {
        this.nodeType = nodeType;
    }

    public String getNodeId() {
        return nodeId;
    }

    public void setNodeId(String nodeId) {
        this.nodeId = nodeId;
    }
}

package com.campus.notify.domain;

/**
 * 未读数，契约 §7.3 出参结构 {total, byType{WARNING,NOTICE,SYSTEM}}。
 *
 * <p>三个分项单独存而不是只存总数：前端红点要按类型分别显示，
 * 只存总数会导致"点开预警后通知红点也跟着消失"这类错乱。
 */
public class UnreadCount {

    private int total;
    private int warning;
    private int notice;
    private int system;

    public UnreadCount() {
    }

    public UnreadCount(int warning, int notice, int system) {
        this.warning = warning;
        this.notice = notice;
        this.system = system;
        this.total = warning + notice + system;
    }

    public int getTotal() {
        return total;
    }

    public void setTotal(int total) {
        this.total = total;
    }

    public int getWarning() {
        return warning;
    }

    public void setWarning(int warning) {
        this.warning = warning;
    }

    public int getNotice() {
        return notice;
    }

    public void setNotice(int notice) {
        this.notice = notice;
    }

    public int getSystem() {
        return system;
    }

    public void setSystem(int system) {
        this.system = system;
    }

    /** 加一条未读 */
    public void increment(String msgType) {
        if ("WARNING".equals(msgType)) {
            warning++;
        } else if ("SYSTEM".equals(msgType)) {
            system++;
        } else {
            notice++;
        }
        total = warning + notice + system;
    }

    /** 减一条未读；下限 0，防止重复标记已读把计数打成负数 */
    public void decrement(String msgType) {
        if ("WARNING".equals(msgType)) {
            warning = Math.max(0, warning - 1);
        } else if ("SYSTEM".equals(msgType)) {
            system = Math.max(0, system - 1);
        } else {
            notice = Math.max(0, notice - 1);
        }
        total = warning + notice + system;
    }
}

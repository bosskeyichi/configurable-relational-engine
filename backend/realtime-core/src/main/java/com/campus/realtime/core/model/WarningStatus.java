package com.campus.realtime.core.model;

import java.util.Set;

/**
 * 预警处置状态机（ADR-16 确认 Q-J）：{@code PENDING → FOLLOWING → CLOSED}。
 *
 * <p>状态流转规则（越权流转返回错误码 40005，见 docs/API契约.md §0.5）：</p>
 * <ul>
 *   <li>PENDING → FOLLOWING（辅导员首次跟进）</li>
 *   <li>PENDING → CLOSED（直接关闭，例如误报）</li>
 *   <li>FOLLOWING → FOLLOWING（追加跟进记录）</li>
 *   <li>FOLLOWING → CLOSED（处置完成）</li>
 *   <li>CLOSED → 任何状态 <b>非法</b>（40005）</li>
 * </ul>
 */
public enum WarningStatus {
    PENDING,
    FOLLOWING,
    CLOSED;

    /** 是否允许流转到目标状态。 */
    public boolean canTransitTo(WarningStatus target) {
        if (target == null) {
            return false;
        }
        switch (this) {
            case PENDING:
                return target == FOLLOWING || target == CLOSED;
            case FOLLOWING:
                return target == FOLLOWING || target == CLOSED;
            case CLOSED:
                return false;
            default:
                return false;
        }
    }

    public static Set<WarningStatus> all() {
        return Set.of(PENDING, FOLLOWING, CLOSED);
    }

    public static WarningStatus of(String raw) {
        if (raw == null || raw.isBlank()) {
            return PENDING;
        }
        return WarningStatus.valueOf(raw.trim().toUpperCase());
    }
}

package com.campus.realtime.core.model;

/**
 * 预警级别（对应 {@code campus_realtime.warning_event.level}，取值与 docs/数据库设计.md §6.2 一致）。
 */
public enum WarningLevel {
    HIGH,
    MEDIUM,
    LOW;

    public static WarningLevel of(String raw) {
        if (raw == null || raw.isBlank()) {
            return MEDIUM;
        }
        try {
            return WarningLevel.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return MEDIUM;
        }
    }
}

package com.campus.graph.position;

import java.time.Instant;

/**
 * 一条位置记录。坐标系已统一为 WGS84：GCJ-02 之类的转换在各适配器里做完，
 * 内核只认这一种坐标，否则同一份轨迹在不同来源下对不上位置。
 *
 * <p>电量与精度跟着同一条记录走：失联、漂移、低电量这三类判断都只看单条记录，
 * 拆成两次上报会在合并时产生时间差，误判就是这么来的。
 */
public record PositionFix(String deviceId, String courierId,
                          double lng, double lat,
                          double speedMps, int accuracyM, double batteryPct,
                          Instant reportedAt) {

    public PositionFix {
        if (deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException("设备 id 不能为空");
        }
        if (courierId == null || courierId.isBlank()) {
            throw new IllegalArgumentException("人员 id 不能为空");
        }
        if (lng < -180d || lng > 180d) {
            throw new IllegalArgumentException("经度越界：" + lng);
        }
        if (lat < -90d || lat > 90d) {
            throw new IllegalArgumentException("纬度越界：" + lat);
        }
        if (accuracyM < 0) {
            throw new IllegalArgumentException("精度不能为负：" + accuracyM);
        }
        if (batteryPct < 0d || batteryPct > 100d) {
            throw new IllegalArgumentException("电量必须在 0-100：" + batteryPct);
        }
        if (reportedAt == null) {
            throw new IllegalArgumentException("上报时间不能为空");
        }
    }
}

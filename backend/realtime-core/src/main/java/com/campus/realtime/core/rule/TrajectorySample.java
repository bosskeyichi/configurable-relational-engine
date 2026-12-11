package com.campus.realtime.core.rule;

import java.time.Instant;

/**
 * 一个轨迹采样点。
 *
 * <p>为什么单独成 record 而不是用 Map：判定要逐点算距离与隐含速度，字段名写错在 Map 里
 * 不会报错，只会在运行期拿到 null 然后算出一个 0 速度，看起来像"没有超速"——这类静默错
 * 在轨迹数据上特别难发现。
 *
 * @param at       采样时刻
 * @param lng      经度
 * @param lat      纬度
 * @param speedMps 设备上报速度（米/秒），仅用于证据展示；判定用的是相邻点隐含速度
 */
public record TrajectorySample(Instant at, double lng, double lat, Double speedMps) {

    public TrajectorySample {
        if (at == null) {
            throw new IllegalArgumentException("采样时刻不能为空");
        }
        if (Math.abs(lng) > 180d || Math.abs(lat) > 90d) {
            throw new IllegalArgumentException("经纬度越界：" + lng + "," + lat);
        }
    }

    public TrajectorySample(Instant at, double lng, double lat) {
        this(at, lng, lat, null);
    }
}

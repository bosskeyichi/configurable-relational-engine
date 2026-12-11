package com.campus.graph.position;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 演示轨迹生成。
 *
 * <p><b>为什么要有这个类，以及它的边界</b>：实时地图需要「移动的点」，
 * 而真实定位依赖设备上报——没有设备就没有数据，界面只能空白。
 * 这个类按固定路线生成可预期的移动点，让地图能被看到、被验证。
 *
 * <p>它产出的每一条都带 {@code source: "demo"}，前端据此在界面上标明
 * 「演示数据」。这不是礼貌性标注：把模拟坐标当成真实位置展示，
 * 会让看的人对系统能力产生错误判断，比界面空白更糟。
 *
 * <p>生成是确定性的：同一组参数永远得到同一条轨迹。
 * 随机数用固定种子，刷新页面看到的路线不会突变——
 * 演示时「怎么点一下位置就变了」很难解释。
 */
@Service
public class DemoTrajectoryService {

    /** 演示区域中心（北京国贸附近）。选城市的真实坐标，底图上才看得出是在移动。 */
    private static final double CENTER_LNG = 116.4600;
    private static final double CENTER_LAT = 39.9088;

    /** 半径约 1.2 公里，步行/骑行尺度，符合校园与园区配送的实际范围。 */
    private static final double RADIUS_DEG = 0.011;

    /**
     * 生成一批移动点。
     *
     * @param count 点的数量，按需裁剪到 1..200
     * @param seed  轨迹种子；同一种子同一路线，便于复现与自检
     */
    public Map<String, Object> generate(int count, int seed) {
        int n = Math.max(1, Math.min(200, count));
        Random rnd = new Random(seed);
        List<Map<String, Object>> points = new ArrayList<>();
        Instant base = Instant.now().minusSeconds(n * 5L);

        // 三条环形路线，每条起点相位不同：单条路线看起来像原地打转，
        // 三条叠在一起更像真实的多目标调度。
        for (int i = 0; i < n; i++) {
            int lane = i % 3;
            double phase = (i / 3.0) * 0.35 + lane * 2.1;
            double wobble = Math.sin(phase * 3.7) * 0.0016;
            double lng = CENTER_LNG + Math.cos(phase) * RADIUS_DEG + wobble;
            double lat = CENTER_LAT + Math.sin(phase) * RADIUS_DEG * 0.72 + wobble;

            Map<String, Object> p = new LinkedHashMap<>();
            p.put("deviceId", "demo-" + (lane + 1));
            p.put("lng", round(lng, 6));
            p.put("lat", round(lat, 6));
            p.put("speedKmh", round(8 + rnd.nextDouble() * 14, 1));
            p.put("reportedAt", base.plusSeconds(i * 5L).toString());
            points.add(p);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", "demo");
        out.put("note", "演示轨迹：坐标由后端按固定路线生成，不是真实设备上报");
        out.put("center", Map.of("lng", CENTER_LNG, "lat", CENTER_LAT));
        out.put("points", points);
        return out;
    }

    private static double round(double v, int scale) {
        double f = Math.pow(10, scale);
        return Math.round(v * f) / f;
    }
}

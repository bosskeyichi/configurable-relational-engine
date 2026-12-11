package com.campus.graph.position;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 跑腿订单的配送路径。
 *
 * <p><b>为什么需要它</b>：地图上原来只有一堆没有来源的移动点，与业务没有关系。
 * 真实跑腿场景里，用户打开页面想知道的是「我这一单现在到哪了」——
 * 取件点、当前跑腿者位置、送达点，以及预计还要多久。
 *
 * <p><b>数据来源的边界</b>：这里的位置是按订单状态推算的，不是真实 GPS。
 * 状态决定进度：已发布=在取件点等待，已接单=在路上，已取件=取件点出发，
 * 已送达=到达送达点。响应里带 {@code source: "derived"}，
 * 前端据此标明「按订单状态推算」，不冒充真实定位。
 *
 * <p>按状态推算而不是随机生成：随机点会让人以为系统在乱猜；
 * 按状态推算至少语义正确——已送达的单，点就在送达点上。
 */
@Service
public class OrderRouteService {

    /** 状态到进度的映射。进度 0 在取件点，1 在送达点。 */
    private static final Map<String, Double> PROGRESS = Map.of(
            "published", 0.0,
            "accepted", 0.25,
            "picked", 0.55,
            "delivered", 0.9,
            "confirmed", 1.0,
            "cancelled", 0.0);

    /**
     * 生成一条配送路径。
     *
     * @param taskId      订单号，用作随机种子——同一单每次看到的路线一致
     * @param status      当前状态；未知状态按已发布处理
     * @param pickupLng   取件点经度
     * @param pickupLat   取件点纬度
     * @param deliverLng  送达点经度
     * @param deliverLat  送达点纬度
     */
    public Map<String, Object> route(String taskId, String status,
                                     double pickupLng, double pickupLat,
                                     double deliverLng, double deliverLat) {
        String st = status == null ? "published" : status.trim().toLowerCase();
        double progress = PROGRESS.getOrDefault(st, 0.0);

        List<Map<String, Object>> points = new ArrayList<>();
        points.add(point("取件点", pickupLng, pickupLat, 0.0, st));

        /* 中间点走一条轻微弯曲的线：直线看着像两点连线的示意图，
         * 略微弯折更像真实路面。弯曲幅度由订单号决定，同一单固定。
         * 种子必须稳定：用 hashCode 在负数时会得到负种子，
         * Random 接受它，但同一单在同一进程里必须每次一致，所以取绝对值。 */
        int seed = Math.abs(String.valueOf(taskId).hashCode());
        Random rnd = new Random(seed);
        double bend = (rnd.nextDouble() - 0.5) * 0.004;

        int steps = 12;
        for (int i = 1; i < steps; i++) {
            double t = (double) i / steps;
            double lng = pickupLng + (deliverLng - pickupLng) * t + bend * Math.sin(Math.PI * t);
            double lat = pickupLat + (deliverLat - pickupLat) * t + bend * 0.6 * Math.sin(Math.PI * t);
            points.add(point("途中 " + i, round(lng, 6), round(lat, 6), t, st));
        }
        points.add(point("送达点", deliverLng, deliverLat, 1.0, st));

        // 当前跑腿者位置：在路径上按进度插值，而不是另起一个随机点
        Map<String, Object> courier = interpolate(points, progress);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("taskId", taskId);
        out.put("status", st);
        out.put("source", "derived");
        out.put("note", "路径按订单状态推算，不是真实 GPS 轨迹");
        out.put("progress", round(progress, 2));
        out.put("points", points);
        out.put("courier", courier);
        // 剩余距离按剩余进度折算，取件到送达的直线距离乘以 1.15 的绕行系数
        double straightKm = haversineKm(pickupLng, pickupLat, deliverLng, deliverLat);
        out.put("remainingKm", round(straightKm * 1.15 * (1 - progress), 2));
        out.put("updatedAt", Instant.now().toString());
        return out;
    }

    private Map<String, Object> point(String name, double lng, double lat, double t, String status) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", name);
        p.put("lng", lng);
        p.put("lat", lat);
        p.put("t", round(t, 2));
        p.put("reached", t <= PROGRESS.getOrDefault(status, 0.0) + 1e-9);
        return p;
    }

    private Map<String, Object> interpolate(List<Map<String, Object>> points, double progress) {
        for (int i = 0; i + 1 < points.size(); i++) {
            double t0 = (double) points.get(i).get("t");
            double t1 = (double) points.get(i + 1).get("t");
            if (progress >= t0 && progress <= t1) {
                double span = t1 - t0;
                double k = span < 1e-9 ? 0 : (progress - t0) / span;
                double lng = (double) points.get(i).get("lng")
                        + ((double) points.get(i + 1).get("lng") - (double) points.get(i).get("lng")) * k;
                double lat = (double) points.get(i).get("lat")
                        + ((double) points.get(i + 1).get("lat") - (double) points.get(i).get("lat")) * k;
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("lng", round(lng, 6));
                c.put("lat", round(lat, 6));
                c.put("at", points.get(i).get("name"));
                return c;
            }
        }
        Map<String, Object> last = points.get(points.size() - 1);
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("lng", last.get("lng"));
        c.put("lat", last.get("lat"));
        c.put("at", last.get("name"));
        return c;
    }

    /** 球面距离，公里。用于给用户一个量级正确的「还剩多远」。 */
    private double haversineKm(double lng1, double lat1, double lng2, double lat2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private static double round(double v, int scale) {
        double f = Math.pow(10, scale);
        return Math.round(v * f) / f;
    }
}

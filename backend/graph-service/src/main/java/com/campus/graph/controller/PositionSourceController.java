package com.campus.graph.controller;

import com.campus.graph.common.R;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.position.AmapPositionSource;
import com.campus.graph.position.PositionFix;
import com.campus.graph.engine.SceneConfigLoader;
import com.campus.graph.engine.SceneRegistry;
import com.campus.graph.position.PositionSource;
import com.campus.graph.position.PositionSourceSettings;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 位置源状态接口。只读，不触发取数。
 *
 * <p>为什么单独成一个控制器而不塞进 {@code /api/graph/scene/list}：list 是场景切换页
 * 的入口，位置源健康状态会被前端轮询，频率不同；混在一起会让场景配置也跟着被高频读。
 *
 * <p>返回里只有"是否已配置密钥"的布尔值，没有密钥本身，也没有环境变量的值。
 */
@RestController
@RequestMapping("/api/graph/scene/position-source")
public class PositionSourceController {

    private final GraphSceneTypes sceneTypes;
    /** 真实定位源不可用时的降级数据源；响应里会标明来源为 demo。 */
    private final com.campus.graph.position.DemoTrajectoryService demoTracks;
    /** 按订单状态推算配送路径；让地图上的点与业务真正对应。 */
    private final com.campus.graph.position.OrderRouteService orderRoutes;

    public PositionSourceController(GraphSceneTypes sceneTypes,
                                    com.campus.graph.position.DemoTrajectoryService demoTracks,
                                    com.campus.graph.position.OrderRouteService orderRoutes) {
        this.sceneTypes = sceneTypes;
        this.demoTracks = demoTracks;
        this.orderRoutes = orderRoutes;
    }

    /**
     * 实际拉一次位置，用于验证位置源真的能出数据。
     *
     * <p>为什么要这个端点：{@code /status} 只报「密钥配了没、源装配成没」，
     * 那两件事都成立不等于接口真的通——高德猎鹰接口就是典型例子：
     * 密钥有效、装配成功，调用却返回 20003。没有这条实际调用，
     * 「位置源可用」只是一个静态判断。
     *
     * <p>只读：拉到的位置不落库，仅供运维确认链路。
     */
    @GetMapping("/probe")
    public R<Map<String, Object>> probe() {
        Map<String, Object> out = new LinkedHashMap<>();
        SceneRegistry registry = sceneTypes.registryOrNull();
        if (registry == null) {
            out.put("ok", false);
            out.put("reason", "未找到场景配置目录");
            return R.ok(out);
        }
        SceneConfigLoader loader = registry.loader();
        PositionSourceSettings settings = PositionSourceSettings.load(loader.engineRoot());
        try {
            PositionSource source = settings.createSource();
            out.put("kind", source.kind());
            out.put("available", source.available());
            /* 用固定的一批探针设备触发真实调用。
             * 不能直接调 poll(3)：那个方法在没有设备清单时按设计返回空列表
             * （位置源不该凭空决定查哪些设备），拿它当「接口通不通」的判据会永远为假。
             * 这里显式给探针设备，让下游真的发一次 HTTP。 */
            java.util.List<PositionFix> fixes;
            if (source instanceof AmapPositionSource amap) {
                fixes = amap.pollDevices(
                        java.util.List.of("probe-1", "probe-2", "probe-3"), 3);
            } else {
                fixes = source.poll(3);
            }
            out.put("count", fixes.size());
            out.put("ok", !fixes.isEmpty());
            if (!fixes.isEmpty()) {
                PositionFix f = fixes.get(0);
                out.put("sample", Map.of(
                        "lng", f.lng(), "lat", f.lat(),
                        "accuracyM", f.accuracyM(),
                        "reportedAt", f.reportedAt().toString()));
            } else {
                out.put("reason", "位置源返回空列表：可能是 IP 为境外、Key 无该接口权限，或网络不通");
            }
            return R.ok(out);
        } catch (RuntimeException ex) {
            out.put("ok", false);
            out.put("reason", ex.getMessage());
            return R.ok(out);
        }
    }

    /**
     * 实时地图用的轨迹点。
     *
     * <p>优先返回真实定位源的点；定位源不可用或没有设备时降级为演示轨迹，
     * 并在响应里用 {@code source} 明确区分 {@code real} / {@code demo}。
     * 前端据此在界面上标注数据性质——把演示坐标当真实位置展示，
     * 会让人对系统能力做出错误判断。
     */
    @GetMapping("/trajectory")
    public R<Map<String, Object>> trajectory(
            @org.springframework.web.bind.annotation.RequestParam(required = false) Integer count,
            @org.springframework.web.bind.annotation.RequestParam(required = false) Integer seed) {
        int n = count == null ? 24 : count;
        int s = seed == null ? 20260101 : seed;
        Map<String, Object> out = new LinkedHashMap<>();
        SceneRegistry registry = sceneTypes.registryOrNull();
        if (registry != null) {
            try {
                PositionSourceSettings settings =
                        PositionSourceSettings.load(registry.loader().engineRoot());
                PositionSource source = settings.createSource();
                java.util.List<PositionFix> fixes = source.poll(n);
                if (!fixes.isEmpty()) {
                    java.util.List<Map<String, Object>> pts = new java.util.ArrayList<>();
                    for (PositionFix f : fixes) {
                        Map<String, Object> p = new LinkedHashMap<>();
                        p.put("deviceId", f.deviceId());
                        p.put("lng", f.lng());
                        p.put("lat", f.lat());
                        // 存储层用米每秒；界面显示公里每小时，这里换算而不是让前端猜单位
                        p.put("speedKmh", Math.round(f.speedMps() * 3.6 * 10) / 10.0);
                        p.put("reportedAt", f.reportedAt().toString());
                        pts.add(p);
                    }
                    out.put("source", "real");
                    out.put("note", "真实定位源上报");
                    out.put("center", Map.of("lng", pts.get(0).get("lng"), "lat", pts.get(0).get("lat")));
                    out.put("points", pts);
                    return R.ok(out);
                }
                out.put("degradedReason", "定位源未返回坐标（无设备上报或 Key 无该接口权限）");
            } catch (RuntimeException ex) {
                out.put("degradedReason", "定位源不可用：" + ex.getMessage());
            }
        } else {
            out.put("degradedReason", "场景配置未加载");
        }
        // 降级：给出演示轨迹，但明确标注来源
        Map<String, Object> demo = demoTracks.generate(n, s);
        demo.putAll(out);
        demo.put("source", "demo");
        return R.ok(demo);
    }

    /**
     * 一张跑腿单的配送路径与当前位置。
     *
     * <p>地图原来只有一堆与业务无关的移动点，用户看不出「我这一单到哪了」。
     * 这个接口按订单状态推算进度：已发布在取件点、已接单在路上、已送达在终点。
     * 坐标是按状态推算的，响应里带 {@code source: "derived"}，
     * 前端据此标明来源，不冒充真实 GPS。
     *
     * <p>取件/送达点由调用方给：真实业务里它们来自订单记录，这里不重复存一份。
     */
    @GetMapping("/order-route")
    public R<Map<String, Object>> orderRoute(
            @org.springframework.web.bind.annotation.RequestParam String taskId,
            @org.springframework.web.bind.annotation.RequestParam(required = false) String status,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "116.3975") double pickupLng,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "39.9087") double pickupLat,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "116.4300") double deliverLng,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "39.9200") double deliverLat) {
        return R.ok(orderRoutes.route(taskId, status, pickupLng, pickupLat, deliverLng, deliverLat));
    }

    @GetMapping("/status")
    public R<Map<String, Object>> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        SceneRegistry registry = sceneTypes.registryOrNull();
        if (registry == null) {
            out.put("source", "enums");
            out.put("note", "未找到场景配置目录，位置源按默认模拟源处理");
            out.put("kind", "simulate");
            return R.ok(out);
        }
        SceneConfigLoader loader = registry.loader();
        PositionSourceSettings settings = PositionSourceSettings.load(loader.engineRoot());
        out.put("source", "config");
        // 原值与归一值都给：前端照原值显示不会突然变，运维排查时也该看到配置里实际写的是什么
        out.put("kind", settings.rawKind());
        out.put("kindNormalized", settings.kind());
        out.put("amapKeyEnv", settings.amapKeyEnv());
        // 只暴露是否配置了密钥。读了值就进了内存，返回时难免被日志或抓包带走
        out.put("amapKeyConfigured", System.getenv(settings.amapKeyEnv()) != null);
        out.put("simulate", Map.of(
                "seed", settings.simulate().seed(),
                "devices", settings.simulate().deviceCount(),
                "reportIntervalSeconds", settings.simulate().reportIntervalSeconds(),
                "driftMps", settings.simulate().driftMps()));
        try {
            PositionSource source = settings.createSource();
            out.put("available", source.available());
        } catch (RuntimeException e) {
            // 装配失败不抛给前端：状态页要能显示"为什么不可用"，抛 500 就看不到原因了
            out.put("available", false);
            out.put("error", e.getMessage());
        }
        return R.ok(out);
    }
}

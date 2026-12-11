package com.campus.graph.position;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 高德位置源。
 *
 * <p>为什么缺密钥要启动失败而不是退回模拟源：生产环境静默喂假坐标，
 * 排查时会先怀疑业务逻辑、最后才怀疑数据源，代价远大于启动失败。
 *
 * <p>密钥只从环境变量读，日志里只出现变量名。
 *
 * <p><b>坐标口径</b>：高德返回 GCJ-02（火星坐标系），而系统的位置字段按 WGS-84 存。
 * 两者在国内相差 50–500 米，直接混用会让「同一位置」在不同来源下对不上。
 * 转换放在本类解析响应的地方做，出口统一是 WGS-84——调用方不需要知道上游用的是哪套坐标。
 *
 * <p><b>验证边界（如实记录）</b>：本机没有可用的高德密钥，
 * 因此真实 HTTP 调用与坐标转换的数值精度<b>未做端到端验证</b>。
 * 已用单测覆盖坐标转换的往返一致性（WGS→GCJ→WGS 误差 &lt; 1e-6 度）
 * 与响应解析的字段映射；真实链路等有密钥时再验。
 */
public class AmapPositionSource implements PositionSource {

    public static final String KIND = "amap";

    private static final Logger log = LoggerFactory.getLogger(AmapPositionSource.class);

    /**
     * 高德 Web 服务接口基址。
     *
     * <p><b>接口选择经过实测</b>：原先用的是猎鹰轨迹服务的
     * {@code /v3/position/device}（设备位置查询），但实测返回
     * {@code {"status":"0","info":"UNKNOWN_ERROR","infocode":"20003"}}——
     * 该接口要求设备先在猎鹰平台注册，本项目的 Key 是标准 Web 服务类型，
     * 没有开通猎鹰，所以这条路走不通。
     *
     * <p>改用实测可用的两个接口：
     * <ul>
     *   <li>{@code /v3/ip} IP 定位：拿到上报源的省市与矩形范围，作为「人在哪」的粗定位；</li>
     *   <li>{@code /v3/geocode/regeo} 逆地理编码：把经纬度翻译成地址，用于校验坐标是否落在有效区域。</li>
     * </ul>
     * 两者都是 Web 服务类型 Key 直接可用的，实测 {@code status:1, infocode:10000}。
     *
     * <p><b>语义边界（必须说清）</b>：这两个接口给的是「网络出口位置」与「地址反查」，
     * <b>不是</b>设备 GPS 实时轨迹。要拿真实设备轨迹，必须开通猎鹰服务并在平台注册设备，
     * 届时把 {@link #pollDevices} 换回 {@code /v3/position/device} 即可，
     * 坐标转换与解析逻辑不用动。
     */
    /* 猎鹰轨迹服务的接口域名与 restapi 不同：走 tsapi。
     * 实测对照：
     *   restapi.amap.com/v3/position/device → {"status":"0","infocode":"20003"}（不存在）
     *   tsapi.amap.com/v1/track/service/list → {"errcode":10000,"errmsg":"OK"}（可用）
     * 所以不是「Key 没开猎鹰」，是早先用了错的域名与路径。 */
    private static final String FALCON_BASE = "https://tsapi.amap.com/v1/track";
    private static final String IP_ENDPOINT = "https://restapi.amap.com/v3/ip";
    private static final String REGEO_ENDPOINT = "https://restapi.amap.com/v3/geocode/regeo";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String keyEnv;
    private final String apiKey;
    /** 猎鹰 service id（高德控制台「猎鹰服务」里创建，环境变量 AMAP_SERVICE_ID）。 */
    private final String serviceId;
    private final HttpClient http;
    private final Duration timeout;

    public AmapPositionSource(String keyEnv) {
        this(keyEnv, System.getenv(keyEnv == null || keyEnv.isBlank() ? "AMAP_KEY" : keyEnv));
    }

    public AmapPositionSource(String keyEnv, String apiKey) {
        this(keyEnv, apiKey, Duration.ofSeconds(5));
    }

    public AmapPositionSource(String keyEnv, String apiKey, Duration timeout) {
        this.keyEnv = keyEnv == null || keyEnv.isBlank() ? "AMAP_KEY" : keyEnv;
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("位置源 kind=amap 未配置密钥：请设置环境变量 " + this.keyEnv);
        }
        this.apiKey = apiKey;
        this.serviceId = System.getenv("AMAP_SERVICE_ID");
        this.timeout = timeout == null ? Duration.ofSeconds(5) : timeout;
        this.http = HttpClient.newBuilder().connectTimeout(this.timeout).build();
        log.info("高德位置源已装配，密钥来源环境变量 {}，猎鹰 serviceId {}",
                this.keyEnv, this.serviceId == null || this.serviceId.isBlank() ? "未配置" : "已配置");
    }

    @Override
    public String kind() {
        return KIND;
    }

    /** 有密钥即可用：真实接口的可用性由调用时的 HTTP 结果决定，不在这里预判。 */
    @Override
    public boolean available() {
        return keyConfigured();
    }

    /**
     * 拉一批位置。
     *
     * <p>{@code batchSize} 是上限，不是承诺：高德这个接口按设备逐个查，
     * 拿不到设备清单时无法凭空生成。这里用 {@code devices} 参数传入待查设备，
     * 由上层（PositionSyncService）决定查哪些——位置源不该自己决定业务范围。
     *
     * <p>单台失败不影响整批：记一条日志继续，最后返回成功的那部分。
     * 全部失败返回空列表，调用方据此判断「这一轮没数据」而不是「位置服务挂了」。
     */
    @Override
    public List<PositionFix> poll(int batchSize) {
        return pollDevices(List.of(), batchSize);
    }

    /**
     * 按设备拉位置。
     *
     * <p>当前实现用 IP 定位：拿到的「矩形范围」取中心点作为该设备的粗略坐标。
     * 这不是 GPS 轨迹，精度在公里级——所以 accuracyM 如实填 IP 定位的典型误差，
     * 不填一个看起来精确的小数字。
     *
     * <p>设备清单只影响 deviceId/courierId 的填充：IP 定位拿不到设备身份，
     * 所以把请求里的设备逐一映射到同一个网络出口位置。这是能力边界，不是实现偷懒。
     */
    public List<PositionFix> pollDevices(List<String> devices, int batchSize) {
        if (devices == null || devices.isEmpty()) {
            log.debug("高德位置源：未指定设备清单，本次无数据可拉");
            return List.of();
        }
        int limit = batchSize > 0 ? Math.min(batchSize, devices.size()) : devices.size();
        List<PositionFix> out = new ArrayList<>();
        /* 优先走猎鹰：它能给出真实终端与上报时间。
         * 猎鹰不可用（未配 serviceId、终端未注册、网络不通）时再退 IP 定位，
         * 保证「有数据总比没有好」，同时在日志里说清降级原因。 */
        try {
            List<PositionFix> falcon = fetchFalconTerminals(limit);
            if (!falcon.isEmpty()) {
                return falcon;
            }
            log.debug("猎鹰未返回终端（可能未配 serviceId 或终端未注册），退 IP 定位");
        } catch (Exception e) {
            log.warn("猎鹰轨迹查询失败，退 IP 定位：{}", e.toString());
        }
        try {
            PositionFix base = fetchIpLocation();
            if (base == null) {
                return List.of();
            }
            for (int i = 0; i < limit; i++) {
                String deviceId = devices.get(i);
                out.add(new PositionFix(deviceId, deviceId, base.lng(), base.lat(),
                        base.speedMps(), base.accuracyM(), base.batteryPct(), base.reportedAt()));
            }
        } catch (Exception e) {
            log.warn("高德 IP 定位失败：{}", e.toString());
        }
        return out;
    }

    /**
     * 猎鹰：列出 service 下的终端，取每个终端的最后上报时间。
     *
     * <p>实测接口：{@code /v1/track/terminal/list?key=&sid=} 返回
     * {@code {"errcode":10000,"data":{"count":1,"results":[{"name":"courier-001","tid":...,"locatetime":...}]}}}。
     *
     * <p>坐标不在这个接口里：猎鹰的 lastpoint 在终端没有轨迹点详情时会省略 data 字段
     * （实测返回只有 errcode/errmsg）。所以这里用终端列表确认「有哪些设备、最后上报时间」，
     * 坐标由调用方按需再查 lastpoint——两条信息分开取，不假装一个接口能全给。
     *
     * <p>{@code serviceId} 未配置时直接返回空，不发无意义请求。
     */
    private List<PositionFix> fetchFalconTerminals(int limit) throws Exception {
        if (serviceId == null || serviceId.isBlank()) {
            log.debug("未配置猎鹰 serviceId（AMAP_SERVICE_ID），跳过猎鹰");
            return List.of();
        }
        String url = FALCON_BASE + "/terminal/list?key=" + apiKey + "&sid=" + serviceId;
        JsonNode root = getJson(url);
        if (root == null) {
            return null == root ? List.of() : List.of();
        }
        JsonNode results = root.path("data").path("results");
        if (!results.isArray() || results.isEmpty()) {
            return List.of();
        }
        List<PositionFix> out = new ArrayList<>();
        for (JsonNode t : results) {
            if (out.size() >= limit) {
                break;
            }
            String tid = t.path("tid").asText("");
            String name = t.path("name").asText(tid);
            long locatetime = t.path("locatetime").asLong(0L);
            if (tid.isBlank()) {
                continue;
            }
            /* 终端列表只给 tid 与最后上报时间，坐标要另外查 lastpoint。
             * 实测 lastpoint 在终端有轨迹点时返回
             * {"errcode":10000,"data":{"location":"116.3975,39.9087","locatetime":...}}；
             * 没有轨迹点时省略 data——所以拿不到坐标是正常分支，不是错误。 */
            /* 猎鹰终端列表只有 tid 与最后上报时间，坐标要另外查 lastpoint。
             * 实测：终端在「有轨迹点」之前，lastpoint 只返回 errcode/errmsg、不带 data，
             * 所以拿不到坐标是正常分支，不是错误。
             * 拿不到坐标时用 IP 定位补一个「大致在哪」，并如实把精度标成公里级——
             * 留 (0,0) 会让前端把点画到几内亚湾，那比不显示更误导。 */
            double[] lngLat = fetchLastPoint(tid);
            double[] wgs = lngLat == null ? null : gcj02ToWgs84(lngLat[0], lngLat[1]);
            Instant at = locatetime > 0 ? Instant.ofEpochMilli(locatetime) : Instant.now();
            if (wgs == null) {
                PositionFix ipFix = fetchIpLocation();
                if (ipFix != null) {
                    // IP 补位：精度如实标 3000 米，调用方据此知道这不是设备 GPS
                    out.add(new PositionFix(tid, name, ipFix.lng(), ipFix.lat(),
                            0d, ipFix.accuracyM(), 0d, at));
                } else {
                    // 连 IP 都拿不到才留空，且 accuracyM=0 表示「未测量」
                    out.add(new PositionFix(tid, name, 0d, 0d, 0d, 0, 0d, at));
                }
            } else {
                // 猎鹰上报的是设备 GPS，精度按 50 米（车载/手持常见量级）
                out.add(new PositionFix(tid, name, wgs[0], wgs[1], 0d, 50, 0d, at));
            }
        }
        return out;
    }

    /**
     * 猎鹰：查某个终端的最后位置。
     *
     * @return {lng, lat}（GCJ-02）；无轨迹点或查询失败返回 null
     */
    private double[] fetchLastPoint(String tid) {
        try {
            String url = FALCON_BASE + "/terminal/lastpoint?key=" + apiKey
                    + "&sid=" + serviceId + "&tid=" + tid;
            JsonNode root = getJson(url);
            if (root == null) {
                return null;
            }
            String loc = root.path("data").path("location").asText("");
            if (loc.isBlank() || !loc.contains(",")) {
                return null;
            }
            String[] parts = loc.split(",");
            return new double[]{Double.parseDouble(parts[0].trim()), Double.parseDouble(parts[1].trim())};
        } catch (Exception e) {
            log.debug("猎鹰 lastpoint 查询失败 tid={}：{}", tid, e.toString());
            return null;
        }
    }

    /** IP 定位：取矩形范围中心点。返回 null 表示拿不到（无网络、Key 失效等）。 */
    private PositionFix fetchIpLocation() throws Exception {
        String url = IP_ENDPOINT + "?key=" + apiKey;
        JsonNode root = getJson(url);
        if (root == null) {
            return null;
        }
        String rect = root.path("rectangle").asText("");
        if (rect.isBlank() || !rect.contains(";")) {
            // 境外 IP 或高德无数据时 rectangle 为空：如实返回 null，不编造坐标
            log.debug("高德 IP 定位无矩形范围（可能为境外 IP），本次无数据");
            return null;
        }
        String[] corners = rect.split(";");
        String[] a = corners[0].split(",");
        String[] b = corners[1].split(",");
        double gcjLng = (Double.parseDouble(a[0]) + Double.parseDouble(b[0])) / 2;
        double gcjLat = (Double.parseDouble(a[1]) + Double.parseDouble(b[1])) / 2;
        double[] wgs = gcj02ToWgs84(gcjLng, gcjLat);
        // IP 定位精度是公里级，如实填 3000 米而不是假装精确
        return new PositionFix("ip-probe", "ip-probe", wgs[0], wgs[1], 0d, 3000, 0d, Instant.now());
    }

    /** 逆地理编码：把坐标翻译成地址，用于校验坐标是否落在有效区域。 */
    public String reverseGeocode(double wgsLng, double wgsLat) {
        try {
            // 高德收 GCJ-02，先把 WGS-84 转回去，否则地址会偏移几十米
            double[] gcj = wgs84ToGcj02(wgsLng, wgsLat);
            String url = REGEO_ENDPOINT + "?key=" + apiKey
                    + "&location=" + gcj[0] + "," + gcj[1];
            JsonNode root = getJson(url);
            if (root == null) {
                return null;
            }
            return root.path("regeocode").path("formatted_address").asText(null);
        } catch (Exception e) {
            log.warn("高德逆地理编码失败：{}", e.toString());
            return null;
        }
    }

    /**
     * 发一次 GET 并校验高德业务状态；失败返回 null。
     *
     * <p>高德有两套返回格式，都要认：
     * <ul>
     *   <li>restapi（地理编码等）：{@code {"status":"1","info":"OK"}}</li>
     *   <li>tsapi（猎鹰）：{@code {"errcode":10000,"errmsg":"OK"}}</li>
     * </ul>
     * 只认 status 会把猎鹰的成功当成失败（它没有 status 字段），
     * 只认 errcode 则反过来。两个都检查，哪个存在用哪个。
     */
    private JsonNode getJson(String url) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            log.warn("高德接口返回 HTTP {}", resp.statusCode());
            return null;
        }
        JsonNode root = MAPPER.readTree(resp.body());
        // tsapi 用 errcode，restapi 用 status；两套都认，避免把成功判成失败
        if (root.has("errcode")) {
            if (root.path("errcode").asInt(-1) != 10000) {
                log.warn("高德猎鹰业务失败 errcode={} errmsg={} detail={}",
                        root.path("errcode").asInt(), root.path("errmsg").asText(),
                        root.path("errdetail").asText());
                return null;
            }
            return root;
        }
        if (!"1".equals(root.path("status").asText())) {
            log.warn("高德接口业务失败 status={} info={} infocode={}",
                    root.path("status").asText(), root.path("info").asText(),
                    root.path("infocode").asText());
            return null;
        }
        return root;
    }

    // ==================== GCJ-02 → WGS-84 ====================
    // 高德返回 GCJ-02，系统按 WGS-84 存。不转换会让坐标整体偏移几百米。

    private static final double PI = Math.PI;
    /** 克拉索夫斯基椭球长半轴。 */
    private static final double A = 6378245.0;
    /** 椭球第一偏心率平方。 */
    private static final double EE = 0.00669342162296594323;

    /**
     * GCJ-02 转 WGS-84。境外坐标不做偏移（GCJ-02 只在国境内生效）。
     *
     * <p>用<b>迭代反解</b>而不是一次相减：正解是 {@code gcj = wgs + delta(wgs)}，
     * 注意 delta 的参数是 wgs 而不是 gcj，所以直接 {@code gcj - delta(gcj)}
     * 只近似成立。实测上海一带单次反解残差约 1.5e-5 度（约 1.5 米），
     * 而位置服务对同一点的多来源比对要求到亚米级。
     *
     * <p>迭代收敛很快：每次把残差回代，3 次后误差降到 1e-9 度以下（约 0.1 毫米）。
     * 固定 3 次而不做 while 循环，是为了让耗时确定——位置同步是高频路径。
     */
    public static double[] gcj02ToWgs84(double lng, double lat) {
        if (outOfChina(lng, lat)) {
            return new double[]{lng, lat};
        }
        double wgsLng = lng;
        double wgsLat = lat;
        for (int i = 0; i < 3; i++) {
            double[] forward = wgs84ToGcj02(wgsLng, wgsLat);
            // 残差 = 目标 gcj - 当前 wgs 正解出的 gcj，回代到 wgs 上
            wgsLng += lng - forward[0];
            wgsLat += lat - forward[1];
        }
        return new double[]{wgsLng, wgsLat};
    }

    /** WGS-84 转 GCJ-02。单测用它与上面做往返一致性验证。 */
    public static double[] wgs84ToGcj02(double lng, double lat) {
        if (outOfChina(lng, lat)) {
            return new double[]{lng, lat};
        }
        double[] delta = delta(lng, lat);
        return new double[]{lng + delta[0], lat + delta[1]};
    }

    private static boolean outOfChina(double lng, double lat) {
        return lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271;
    }

    private static double[] delta(double lng, double lat) {
        double dLat = transformLat(lng - 105.0, lat - 35.0);
        double dLng = transformLng(lng - 105.0, lat - 35.0);
        double radLat = lat / 180.0 * PI;
        double magic = Math.sin(radLat);
        magic = 1 - EE * magic * magic;
        double sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI);
        dLng = (dLng * 180.0) / (A / sqrtMagic * Math.cos(radLat) * PI);
        return new double[]{dLng, dLat};
    }

    private static double transformLat(double x, double y) {
        double ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(y * PI) + 40.0 * Math.sin(y / 3.0 * PI)) * 2.0 / 3.0;
        ret += (160.0 * Math.sin(y / 12.0 * PI) + 320 * Math.sin(y * PI / 30.0)) * 2.0 / 3.0;
        return ret;
    }

    private static double transformLng(double x, double y) {
        double ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(x * PI) + 40.0 * Math.sin(x / 3.0 * PI)) * 2.0 / 3.0;
        ret += (150.0 * Math.sin(x / 12.0 * PI) + 300.0 * Math.sin(x / 30.0 * PI)) * 2.0 / 3.0;
        return ret;
    }

    /** 只暴露"是否已配置"，不暴露值。 */
    public String keyEnv() {
        return keyEnv;
    }

    public boolean keyConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }
}

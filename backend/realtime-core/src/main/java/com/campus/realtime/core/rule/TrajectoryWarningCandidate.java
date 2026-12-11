package com.campus.realtime.core.rule;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 轨迹异常告警候选（docs/第六轮时空轨迹异常检测设计.md §2 的字段）。
 *
 * <p>为什么不复用 {@link WarningCandidate}：既有结构只有 studentId/ruleCode/level/bizDate/occurredAt/
 * days/amounts，装不下围栏、偏离量、采样点证据。硬塞进 amounts 之类的位置会让下游无法区分
 * "金额"和"距离"，字段一旦含义漂移就再也对不齐。
 *
 * <p>字段纪律：
 * <ul>
 *   <li>{@code geofence} 可为 null（超速不依赖围栏），但<b>不填占位串</b>——
 *       填了 UNKNOWN 前端的"有围栏/无围栏"分支就永远走有围栏那一支；</li>
 *   <li>{@code evidencePoints} 上限 10 条，超出按时间等距抽样：告警要能人工复核，
 *       不是把原始轨迹整条塞进去；</li>
 *   <li>不含身份明文，{@code subjectId} 用图上的业务 id。</li>
 * </ul>
 */
public final class TrajectoryWarningCandidate {

    /** 证据采样点上限（K-07 确认：10 条）。 */
    public static final int MAX_EVIDENCE_POINTS = 10;

    private final String ruleCode;
    private final String level;
    private final String subjectType;
    private final String subjectId;
    private final Instant occurredAt;
    private final Instant windowFrom;
    private final Instant windowTo;
    private final Geofence geofence;
    private final Deviation deviation;
    private final Speed speed;
    private final GeofenceAnomaly geofenceAnomaly;
    private final Dwell dwell;
    private final List<Point> evidencePoints;
    private final String source;
    private final String sourceDetail;
    private final String dedupKey;
    private final String scorer;

    private TrajectoryWarningCandidate(Builder b) {
        this.ruleCode = b.ruleCode;
        this.level = b.level;
        this.subjectType = b.subjectType;
        this.subjectId = b.subjectId;
        this.occurredAt = b.occurredAt;
        this.windowFrom = b.windowFrom;
        this.windowTo = b.windowTo;
        this.geofence = b.geofence;
        this.deviation = b.deviation;
        this.speed = b.speed;
        this.geofenceAnomaly = b.geofenceAnomaly;
        this.dwell = b.dwell;
        this.evidencePoints = List.copyOf(b.evidencePoints);
        this.source = b.source;
        this.sourceDetail = b.sourceDetail;
        this.dedupKey = b.dedupKey;
        this.scorer = b.scorer;
    }

    public static Builder builder(String ruleCode, String subjectType, String subjectId) {
        return new Builder(ruleCode, subjectType, subjectId);
    }

    public String getRuleCode() {
        return ruleCode;
    }

    public String getLevel() {
        return level;
    }

    public String getSubjectType() {
        return subjectType;
    }

    public String getSubjectId() {
        return subjectId;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public Instant getWindowFrom() {
        return windowFrom;
    }

    public Instant getWindowTo() {
        return windowTo;
    }

    public Geofence getGeofence() {
        return geofence;
    }

    public Deviation getDeviation() {
        return deviation;
    }

    public Speed getSpeed() {
        return speed;
    }

    public GeofenceAnomaly getGeofenceAnomaly() {
        return geofenceAnomaly;
    }

    public Dwell getDwell() {
        return dwell;
    }

    public List<Point> getEvidencePoints() {
        return evidencePoints;
    }

    public String getSource() {
        return source;
    }

    public String getSourceDetail() {
        return sourceDetail;
    }

    public String getDedupKey() {
        return dedupKey;
    }

    public String getScorer() {
        return scorer;
    }

    /**
     * 围栏快照。{@code radiusM} 一并带上，否则事后无法判断当时的围栏有多大。
     *
     * <p>两种形状共存：{@code vertices} 为空表示圆形围栏（用 centerLng/centerLat/radiusM），
     * 非空表示多边形围栏（用顶点序列，centerLng/centerLat 只作局部投影的参考原点）。
     * 之所以保留圆心字段而不是新增一种围栏类型：存量围栏全是圆形，换类型等于让已有的
     * 告警快照与配置对不上；一个字段区分形状，读侧不需要按类型分支。
     *
     * <p>{@code vertices} 里存的是顶点坐标，顺序即多边形边界顺序（首尾自动闭合，不要求重复首点）。
     */
    public record Geofence(String fenceCode, double centerLng, double centerLat, double radiusM,
                           List<Vertex> vertices) {

        /** 一个多边形顶点。经纬度顺序与地图坐标一致。 */
        public record Vertex(double lng, double lat) {
        }

        public Geofence {
            vertices = vertices == null ? List.of() : List.copyOf(vertices);
        }

        /** 圆形围栏。存量配置与既有调用点全部走这个构造，行为零变化。 */
        public Geofence(String fenceCode, double centerLng, double centerLat, double radiusM) {
            this(fenceCode, centerLng, centerLat, radiusM, List.of());
        }

        /** 多边形围栏：顶点即边界，半径不参与判定。 */
        public static Geofence polygon(String fenceCode, List<Vertex> vertices) {
            if (vertices == null || vertices.size() < 3) {
                throw new IllegalArgumentException("多边形围栏至少需要 3 个顶点，收到 "
                        + (vertices == null ? 0 : vertices.size()));
            }
            double lng = vertices.stream().mapToDouble(Vertex::lng).average().orElse(0d);
            double lat = vertices.stream().mapToDouble(Vertex::lat).average().orElse(0d);
            return new Geofence(fenceCode, lng, lat, 0d, vertices);
        }

        /** 是否为多边形围栏。 */
        public boolean isPolygon() {
            return vertices.size() >= 3;
        }

        /**
         * 点到围栏边界的偏移：内部为负（或 0 表示在边界上），外部为正，单位米。
         *
         * <p>圆形口径与改造前完全一致（球面距离减半径），保证既有告警的判定结果不变。
         * 多边形先用局部平面投影再算，理由见 {@link #projectMeters}。
         */
        public double offsetM(double lng, double lat) {
            if (!isPolygon()) {
                return TrajectoryAnomalyRule.haversineM(centerLng, centerLat, lng, lat) - radiusM;
            }
            double[] p = projectMeters(lng, lat);
            double nearest = Double.MAX_VALUE;
            for (int i = 0; i < vertices.size(); i++) {
                Vertex a = vertices.get(i);
                Vertex b = vertices.get((i + 1) % vertices.size());
                double[] pa = projectMeters(a.lng(), a.lat());
                double[] pb = projectMeters(b.lng(), b.lat());
                nearest = Math.min(nearest, distanceToSegment(p[0], p[1], pa[0], pa[1], pb[0], pb[1]));
            }
            return containsPolygon(p[0], p[1]) ? -nearest : nearest;
        }

        /**
         * 经纬度转局部平面米坐标。
         *
         * <p>用等距圆柱近似，以圆心为原点。围栏是城市尺度的（几百米到几公里），
         * 这个近似在几公里内的误差是厘米级，远小于 GPS 本身的误差；
         * 跨城市的超大多边形不在围栏场景里，真出现时应该换投影库而不是调这里。
         */
        private double[] projectMeters(double lng, double lat) {
            double metersPerDegLat = 110540d;
            double metersPerDegLng = 111320d * Math.cos(Math.toRadians(centerLat));
            return new double[]{(lng - centerLng) * metersPerDegLng, (lat - centerLat) * metersPerDegLat};
        }

        /**
         * 射线法判断点是否在多边形内。
         *
         * <p>边界上的点按"内"处理：擦边的点如果判成外，会让贴边行驶的轨迹被判偏离，
         * 而贴边本身是常见行为。奇偶规则对自交多边形没有良定义，配置校验里禁止自交。
         */
        private boolean containsPolygon(double x, double y) {
            boolean inside = false;
            for (int i = 0, j = vertices.size() - 1; i < vertices.size(); j = i++) {
                double[] pi = projectMeters(vertices.get(i).lng(), vertices.get(i).lat());
                double[] pj = projectMeters(vertices.get(j).lng(), vertices.get(j).lat());
                boolean crosses = (pi[1] > y) != (pj[1] > y)
                        && x < (pj[0] - pi[0]) * (y - pi[1]) / (pj[1] - pi[1]) + pi[0];
                if (crosses) {
                    inside = !inside;
                }
            }
            return inside;
        }

        /** 点到线段的最短距离（平面）。 */
        private static double distanceToSegment(double px, double py, double ax, double ay, double bx, double by) {
            double dx = bx - ax;
            double dy = by - ay;
            double lenSq = dx * dx + dy * dy;
            if (lenSq == 0d) {
                return Math.hypot(px - ax, py - ay);
            }
            double t = ((px - ax) * dx + (py - ay) * dy) / lenSq;
            t = Math.max(0d, Math.min(1d, t));
            return Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
        }
    }

    /**
     * 偏离证据。{@code maxDistanceM} 是实际越界距离（出围栏的部分），
     * 与阈值配对记录，供后续按观测分布重标定。
     */
    public record Deviation(double maxDistanceM, int pointsOut, double thresholdM) {
    }

    /** 超速证据：记录实际最大速度，同样是为重标定留观测值。 */
    public record Speed(double maxSpeedMps, double thresholdMps, boolean suspectedDrift) {
    }

    /**
     * 围栏异常证据。
     *
     * <p>{@code kind} 只有两个取值：{@code BREACH}（越界：围栏仍有效但人在外面）与
     * {@code FLAP}（同一围栏反复进出）。两个子类的数据来源不同——BREACH 看当前点与
     * 有效 LOCATED_IN 边的关系，FLAP 看进出事件序列——所以必须留字段区分，
     * 否则运营看到"围栏异常"不知道是要去核围栏配置还是去核人。
     *
     * @param kind       BRECH 或 FLAP
     * @param fenceCode  围栏标识
     * @param offsetM    当前点相对围栏边界的偏移（外正内负），BREACH 时有意义
     * @param enterCount 观察窗内的进入次数，FLAP 时有意义
     * @param exitCount  观察窗内的离开次数，FLAP 时有意义
     */
    public record GeofenceAnomaly(String kind, String fenceCode, double offsetM,
                                  int enterCount, int exitCount) {
    }

    /**
     * 滞留证据：包围半径与停留时长。
     *
     * <p>{@code radiusM} 是这批点实际构成的包围半径，不是阈值——
     * 命中时把它带出来，才能事后判断"到底停得多散"。
     */
    public record Dwell(double radiusM, double dwellSeconds, double thresholdSeconds) {
    }

    /** 证据采样点。不含姓名、手机号等身份字段。 */
    public record Point(double lng, double lat, Instant at, Double speedMps) {
    }

    public static final class Builder {
        private final String ruleCode;
        private final String subjectType;
        private final String subjectId;
        private String level = "MEDIUM";
        private Instant occurredAt;
        private Instant windowFrom;
        private Instant windowTo;
        private Geofence geofence;
        private Deviation deviation;
        private Speed speed;
        private GeofenceAnomaly geofenceAnomaly;
        private Dwell dwell;
        private final List<Point> evidencePoints = new ArrayList<>();
        private String source;
        private String sourceDetail;
        private String dedupKey;
        private String scorer = TrajectoryRuleConfig.SCORER;

        private Builder(String ruleCode, String subjectType, String subjectId) {
            this.ruleCode = ruleCode;
            this.subjectType = subjectType;
            this.subjectId = subjectId;
        }

        public Builder level(String level) {
            this.level = level;
            return this;
        }

        public Builder occurredAt(Instant occurredAt) {
            this.occurredAt = occurredAt;
            return this;
        }

        public Builder window(Instant from, Instant to) {
            this.windowFrom = from;
            this.windowTo = to;
            return this;
        }

        public Builder geofence(Geofence geofence) {
            this.geofence = geofence;
            return this;
        }

        public Builder deviation(Deviation deviation) {
            this.deviation = deviation;
            return this;
        }

        public Builder speed(Speed speed) {
            this.speed = speed;
            return this;
        }

        public Builder geofenceAnomaly(GeofenceAnomaly geofenceAnomaly) {
            this.geofenceAnomaly = geofenceAnomaly;
            return this;
        }

        public Builder dwell(Dwell dwell) {
            this.dwell = dwell;
            return this;
        }

        /**
         * 写入证据点并做上限截断：超限按时间等距抽样，保留首末两点——
         * 端点决定"从哪开始偏、偏到哪"，中间的等距去掉不影响复核。
         */
        public Builder evidence(List<Point> points) {
            evidencePoints.clear();
            if (points == null || points.isEmpty()) {
                return this;
            }
            evidencePoints.addAll(sample(points, MAX_EVIDENCE_POINTS));
            return this;
        }

        public Builder source(String source, String sourceDetail) {
            this.source = source;
            this.sourceDetail = sourceDetail;
            return this;
        }

        public Builder dedupKey(String dedupKey) {
            this.dedupKey = dedupKey;
            return this;
        }

        public Builder scorer(String scorer) {
            this.scorer = scorer;
            return this;
        }

        public TrajectoryWarningCandidate build() {
            if (occurredAt == null) {
                throw new IllegalStateException("occurredAt 不能为空");
            }
            return new TrajectoryWarningCandidate(this);
        }

        /** 等距抽样；不足上限时原样返回。 */
        static List<Point> sample(List<Point> points, int max) {
            if (points.size() <= max) {
                return new ArrayList<>(points);
            }
            List<Point> out = new ArrayList<>(max);
            double step = (points.size() - 1d) / (max - 1d);
            for (int i = 0; i < max; i++) {
                out.add(points.get((int) Math.round(i * step)));
            }
            return out;
        }
    }
}

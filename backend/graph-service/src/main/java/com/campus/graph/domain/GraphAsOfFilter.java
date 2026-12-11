package com.campus.graph.domain;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 截至某时刻的图视图判定：哪些边在那个时刻有效、哪些属性当时已经有值。
 *
 * <p>比较全部转成 {@link Instant} 而不是直接比字符串：validFrom 形如
 * {@code 2026-09-01T08:00:00+08:00}，带不同时区偏移的字符串字典序没有意义，
 * 按字符串比会把 "2026-09-01T00:00:00Z" 判成早于 "2026-09-01T08:00:00+08:00"（实际是同一时刻）。
 *
 * <p>解析失败一律按"有效/可见"处理：宁可多显示一条，也不静默藏数据。
 * 藏数据导致的症状是"这个学生的选课记录莫名少一条"，排查成本远高于多一条。
 */
public final class GraphAsOfFilter {

    /** 边上的时间窗属性名，与 SceneEffectExecutor 写入的口径一致 */
    public static final String VALID_FROM = "validFrom";
    public static final String VALID_TO = "validTo";

    /** 节点属性上的观测时间后缀，写侧约定为 {@code <key>ObservedAt} */
    public static final String OBSERVED_AT_SUFFIX = "ObservedAt";

    /** avg 聚合的写侧辅助后缀：{@code <key>_sum} 与 {@code <key>_n}，读侧还原成 {@code <key>} */
    public static final String AVG_SUM_SUFFIX = "_sum";
    public static final String AVG_COUNT_SUFFIX = "_n";

    /**
     * 存量属性迁移时补写的观测时间基准。
     *
     * <p>取 2026-01-01 而不是 epoch 或当前时刻：补当前时刻会让 asOf 落在业务时间上的历史查询
     * 看不到改造前就存在的属性，可见性直接倒退；补 1970 虽然结果一样，但会把"该属性何时开始存在"
     * 永久答成 1970，属于明知为假的元数据。2026-01-01 早于三份场景配置里最早的业务时间
     * （campus 的 JOINS 段起点 2026-03-05），因此任意业务时刻上的历史查询都与改造前等价。
     */
    public static final Instant MIGRATED_OBSERVED_AT = OffsetDateTime
            .parse("2026-01-01T00:00:00+08:00").toInstant();

    /** 迁移基准的可读写法，与 {@link #MIGRATED_OBSERVED_AT} 是同一时刻 */
    public static final String MIGRATED_OBSERVED_AT_TEXT = "2026-01-01T00:00:00+08:00";

    /** 时刻的统一写法：带偏移、精确到秒 */
    private static final java.time.format.DateTimeFormatter FORMATTER =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

    private GraphAsOfFilter() {
    }

    /**
     * 解析 asOf 参数。
     *
     * @throws IllegalArgumentException 格式不合法，由调用方转成 40001
     */
    public static Instant parse(String asOf) {
        if (asOf == null || asOf.isBlank()) {
            throw new IllegalArgumentException("asOf 不能为空");
        }
        String text = asOf.trim();
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException ignored) {
            // 允许不带偏移量的本地时间：按 UTC 解释会错，这里要求显式偏移，避免歧义
        }
        throw new IllegalArgumentException("asOf 需为 ISO-8601 带时区偏移的时间，例如 2026-09-01T08:00:00+08:00，收到 " + asOf);
    }

    /**
     * 边在 asOf 时刻是否有效。
     *
     * <p>规则：validFrom &lt;= asOf 且（validTo 为空 或 validTo &gt; asOf）。
     * validTo 严格大于而不是大于等于：边在关闭那一刻已经不再有效，
     * 用 &gt;= 会让"9:30 关闭"的边在 9:30 整点查询时仍然出现。
     */
    public static boolean isEdgeActive(Map<String, Object> props, Instant asOf) {
        if (props == null || asOf == null) {
            return true;
        }
        Instant from = readInstant(props.get(VALID_FROM));
        if (from != null && from.isAfter(asOf)) {
            return false;
        }
        Instant to = readInstant(props.get(VALID_TO));
        return to == null || to.isAfter(asOf);
    }

    /**
     * 按 asOf 裁剪节点属性。
     *
     * <p>图节点只存当前值，没有逐次观测的历史序列，因此无法还原"当时的值"。
     * 能做且不撒谎的是：如果某个属性带 {@code <key>ObservedAt} 且该时间晚于 asOf，
     * 说明它在 asOf 之后才被写入，这条查询里就不该出现——否则用户会拿未来数据解释过去。
     * 没有 observedAt 标记的属性（存量数据）保留，与改造前的可见性一致。
     *
     * <p>真正按时刻取历史值需要属性历史表，不在本次范围。
     */
    public static Map<String, Object> visibleProps(Map<String, Object> props, Instant asOf) {
        if (props == null || asOf == null) {
            return props == null ? Map.of() : new LinkedHashMap<>(props);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        props.forEach((key, value) -> {
            if (key.endsWith(OBSERVED_AT_SUFFIX)) {
                // 标记本身不对外暴露；是否可见由对应的值属性决定
                return;
            }
            Instant observedAt = readInstant(props.get(key + OBSERVED_AT_SUFFIX));
            if (observedAt == null || !observedAt.isAfter(asOf)) {
                out.put(key, value);
            }
        });
        return out;
    }

    /**
     * 对外属性：avg 还原 + 按 asOf 裁剪，两个存储实现共用这一个入口。
     *
     * <p>为什么合到一个方法：裁剪与还原分在两处，Neo4j 与内存迟早会跑出两套结果，
     * 而"同一份数据两种存储给出不同历史视图"这类问题在内存在跑的单测里发现不了。
     *
     * <p>asOf 为空时仍做 avg 还原与标记剥离——还原是读侧口径，不是历史查询专属。
     */
    public static Map<String, Object> presentProps(Map<String, Object> props, Instant asOf) {
        Map<String, Object> restored = restoreAvg(props, asOf);
        if (asOf == null) {
            Map<String, Object> out = new LinkedHashMap<>();
            restored.forEach((key, value) -> {
                if (!key.endsWith(OBSERVED_AT_SUFFIX)) {
                    out.put(key, value);
                }
            });
            return out;
        }
        return visibleProps(restored, asOf);
    }

    /**
     * 把 avg 的写侧辅助属性还原成均值。
     *
     * <p>写侧是 {@code <key>_sum} 与 {@code <key>_n}，读侧不还原的话前端拿到两个没人认识的字段，
     * 而真正的 {@code <key>} 根本不出现——接单场景的信誉分就查不出来。
     *
     * <p>只在两个辅助属性同时存在时才认作 avg 聚合：属性名本身可能以 {@code _n} 结尾，
     * 只看后缀会把普通属性误判成聚合的一半。
     *
     * <p>观测时间标记优先取 {@code <key>ObservedAt}（逻辑属性的观测时刻）。它晚于 asOf 时
     * 整组都不输出，否则会出现"值被裁掉、辅助属性还在、还原又把值造回来"的漏洞。
     */
    private static Map<String, Object> restoreAvg(Map<String, Object> props, Instant asOf) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (props == null) {
            return out;
        }
        Set<String> avgKeys = new LinkedHashSet<>();
        props.forEach((key, value) -> {
            if (key.endsWith(AVG_SUM_SUFFIX)) {
                avgKeys.add(key.substring(0, key.length() - AVG_SUM_SUFFIX.length()));
            }
        });
        avgKeys.removeIf(key -> key.isEmpty() || !props.containsKey(key + AVG_COUNT_SUFFIX));
        Set<String> emitted = new LinkedHashSet<>();
        props.forEach((key, value) -> {
            if (key.endsWith(OBSERVED_AT_SUFFIX)) {
                // 标记键统一留到最后由 presentProps/visibleProps 剥离
                out.put(key, value);
                return;
            }
            for (String avgKey : avgKeys) {
                if (key.equals(avgKey + AVG_SUM_SUFFIX)) {
                    putAvg(out, emitted, avgKey, props, asOf);
                    return;
                }
                if (key.equals(avgKey + AVG_COUNT_SUFFIX)) {
                    putAvg(out, emitted, avgKey, props, asOf);
                    return;
                }
            }
            out.put(key, value);
        });
        return out;
    }

    /** 输出一个均值；分母为 0 时不输出该键（除零得到的 Infinity 比缺值更难排查）。 */
    private static void putAvg(Map<String, Object> out, Set<String> emitted, String key,
                               Map<String, Object> props, Instant asOf) {
        if (!emitted.add(key)) {
            return;
        }
        Instant observedAt = readInstant(props.get(key + OBSERVED_AT_SUFFIX));
        if (asOf != null && observedAt != null && observedAt.isAfter(asOf)) {
            return;
        }
        Object sum = props.get(key + AVG_SUM_SUFFIX);
        Object count = props.get(key + AVG_COUNT_SUFFIX);
        if (!(sum instanceof Number s) || !(count instanceof Number c)) {
            return;
        }
        if (c.doubleValue() == 0d) {
            return;
        }
        out.put(key, s.doubleValue() / c.doubleValue());
    }

    /** 宽松解析：支持 ISO 偏移时间与毫秒时间戳，失败返回 null 表示"不参与过滤"。 */
    private static Instant readInstant(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Instant instant) {
            return instant;
        }
        if (raw instanceof Number number) {
            return Instant.ofEpochMilli(number.longValue());
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException ignored) {
            // 落下一步
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    /**
     * 把 Instant 格式化回带偏移的 ISO 字符串，供回显、日志与写入标记使用。
     *
     * <p>固定到秒而不是用 {@code OffsetDateTime.toString()}：后者会省略秒（写成
     * {@code 2026-01-01T00:00+08:00}），同一时刻出现两种写法，做字符串比对的地方
     * 会误判成不同值。这里统一成一种，读写两侧都用它。
     */
    public static String format(Instant instant) {
        return instant == null ? null
                : instant.atOffset(ZoneOffset.ofHours(8)).format(FORMATTER);
    }
}

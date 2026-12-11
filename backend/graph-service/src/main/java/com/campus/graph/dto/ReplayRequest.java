package com.campus.graph.dto;

/**
 * 事件回放入参（契约 §4.13，第九轮候选：回放三参数）。
 *
 * <h3>三个联动参数为什么默认 false</h3>
 * 回放的既有语义是「重投事件」，加联动是扩大语义。默认开会让所有既有调用方的行为
 * 静默变化——「升级后行为变了」这类问题最难查：调用方没改一行代码，写图的结果却多了
 * 一次告警入队与一次重算。因此三个参数都必须是<b>显式选择</b>。
 *
 * <h3>为什么收进 DTO 而不是继续用 Map</h3>
 * 控制器原来逐个 {@code asText(body, "x")} 取值，拼错 key 或类型不对都静默得到 null，
 * 退化成默认值。三个布尔参数一旦静默退化，调用方以为开了联动、实际没开，
 * 而回放结果看起来完全正常。收进 DTO 后类型与默认值都在一处声明。
 *
 * @param sceneId            场景 id，为空时按当前激活场景
 * @param from               窗口起（ISO-8601 带偏移）
 * @param to                 窗口止
 * @param eventTypes         事件类型过滤，空表示不限
 * @param statuses           状态过滤，空时默认 FAILED
 * @param mode               {@code dry-run} 只算不写；{@code apply} 真正执行
 * @param limit              扫描上限
 * @param bindPositionSource 为 true 时重放前校验位置源可用性，不可用直接拒绝
 * @param bindAlertStore     为 true 时重放后把涉及主体写入告警仓储 pending 队列
 * @param recomputeAfter     为 true 时重放后同步触发一次该时间窗的轨迹重算
 */
public record ReplayRequest(String sceneId, String from, String to,
                            java.util.List<String> eventTypes, java.util.List<String> statuses,
                            String mode, Integer limit,
                            boolean bindPositionSource, boolean bindAlertStore,
                            boolean recomputeAfter) {

    /**
     * 从请求体解析。
     *
     * <p>布尔参数只认明确的 true（{@code true} / {@code "true"}），其余一律 false。
     * 不用 {@code Boolean.parseBoolean} 之外的宽松解析（比如把 "yes"/"1" 也当 true）：
     * 联动参数接受模糊输入，等于让人以为随手写个值就能开，而实际是否生效取决于运气。
     */
    public static ReplayRequest fromBody(java.util.Map<String, Object> body) {
        if (body == null) {
            return new ReplayRequest(null, null, null, null, null, null, null, false, false, false);
        }
        return new ReplayRequest(
                asText(body, "sceneId"),
                asText(body, "from"),
                asText(body, "to"),
                asList(body, "eventTypes"),
                asList(body, "statuses"),
                asText(body, "mode"),
                asInt(body, "limit"),
                asBool(body, "bindPositionSource"),
                asBool(body, "bindAlertStore"),
                asBool(body, "recomputeAfter"));
    }

    private static String asText(java.util.Map<String, Object> body, String key) {
        Object value = body.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static Integer asInt(java.util.Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static java.util.List<String> asList(java.util.Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (value instanceof java.util.List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        if (value == null) {
            return java.util.List.of();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return java.util.List.of();
        }
        return java.util.Arrays.stream(text.split(",")).map(String::trim)
                .filter(s -> !s.isEmpty()).toList();
    }

    private static boolean asBool(java.util.Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (value instanceof Boolean b) {
            return b;
        }
        return value != null && "true".equalsIgnoreCase(String.valueOf(value).trim());
    }
}

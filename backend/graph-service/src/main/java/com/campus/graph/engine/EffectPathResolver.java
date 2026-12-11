package com.campus.graph.engine;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

/**
 * effect 里 {@code $.path} 的求值。
 *
 * <p>全部规则收在一个类里，不散落到执行器各处：路径语义一旦分叉，
 * 同一个 {@code $.taskId} 在不同 effect 上取值不一致，排查成本极高。
 *
 * <p>支持三种写法：{@code $.a}、{@code $.a.b}、{@code $[0].a}。
 * 不支持函数调用与运算——表达式能力一旦进配置，就变成没有调试器的脚本语言。
 */
public final class EffectPathResolver {

    private EffectPathResolver() {
    }

    /**
     * 求值。
     *
     * @throws SceneEffectException 路径非法、字段缺失或容器类型不符
     */
    public static JsonNode resolve(String path, JsonNode payload, String eventType, int effectIndex) {
        if (path == null || !path.startsWith("$")) {
            throw new SceneEffectException(eventType, effectIndex, path,
                    "路径必须以 $ 开头：" + path);
        }
        JsonNode current = payload;
        int i = 1;
        while (i < path.length()) {
            char c = path.charAt(i);
            if (c == '.') {
                int start = ++i;
                while (i < path.length() && path.charAt(i) != '.' && path.charAt(i) != '[') {
                    i++;
                }
                String field = path.substring(start, i);
                if (field.isEmpty()) {
                    throw new SceneEffectException(eventType, effectIndex, path, "字段名为空");
                }
                if (current == null || !current.isObject() || !current.has(field)) {
                    throw new SceneEffectException(eventType, effectIndex, path,
                            "字段不存在：" + field);
                }
                current = current.get(field);
            } else if (c == '[') {
                int end = path.indexOf(']', i);
                if (end < 0) {
                    throw new SceneEffectException(eventType, effectIndex, path, "数组下标缺少 ]");
                }
                int index;
                try {
                    index = Integer.parseInt(path.substring(i + 1, end).trim());
                } catch (NumberFormatException e) {
                    throw new SceneEffectException(eventType, effectIndex, path,
                            "数组下标不是整数：" + path.substring(i + 1, end));
                }
                if (current == null || !current.isArray() || index < 0 || index >= current.size()) {
                    throw new SceneEffectException(eventType, effectIndex, path,
                            "数组下标越界：" + index);
                }
                current = current.get(index);
                i = end + 1;
            } else {
                throw new SceneEffectException(eventType, effectIndex, path,
                        "非法字符 '" + c + "'");
            }
        }
        if (current == null || current.isNull()) {
            throw new SceneEffectException(eventType, effectIndex, path, "取值为 null");
        }
        return current;
    }

    /** 取值并转成字符串；数字不加小数点后缀，避免 20210001 变成 20210001.0。 */
    public static String resolveText(String path, JsonNode payload, String eventType, int effectIndex) {
        JsonNode node = resolve(path, payload, eventType, effectIndex);
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isIntegralNumber()) {
            return String.valueOf(node.asLong());
        }
        if (node.isNumber()) {
            double d = node.asDouble();
            return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
        }
        return node.asText();
    }

    /** 取值为数值；非数值抛异常，不静默当 0。 */
    public static double resolveNumber(String path, JsonNode payload, String eventType, int effectIndex) {
        JsonNode node = resolve(path, payload, eventType, effectIndex);
        if (node.isNumber()) {
            return node.asDouble();
        }
        if (node.isTextual()) {
            try {
                return Double.parseDouble(node.asText().trim());
            } catch (NumberFormatException e) {
                throw new SceneEffectException(eventType, effectIndex, path, "不是数值：" + node.asText());
            }
        }
        throw new SceneEffectException(eventType, effectIndex, path, "不是数值：" + node.getNodeType());
    }

    /** 从 Map 取路径值，供不持有 JsonNode 的调用方（如幂等键的兼容路径）使用。 */
    public static Object resolveFromMap(String path, Map<String, Object> data) {
        if (path == null || !path.startsWith("$.")) {
            return null;
        }
        String[] parts = path.substring(2).split("\\.");
        Object current = data;
        for (String part : parts) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(part);
            if (current == null) {
                return null;
            }
        }
        return current;
    }
}

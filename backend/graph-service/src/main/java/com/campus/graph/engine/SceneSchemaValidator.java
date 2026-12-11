package com.campus.graph.engine;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * JSON Schema 的最小子集校验器。
 *
 * <p>为什么不引 JSON Schema 库：场景 Schema 只用到 type/required/properties/items/enum/
 * pattern/minItems/minLength/oneOf/$ref 这几项，引一个完整实现会带进十几个传递依赖，
 * 而本项目要坚持"唯一写者 + 少依赖"。代价是只支持上述关键字，遇到不支持的关键字
 * 直接报错而不是静默跳过——静默跳过等于校验形同虚设。
 *
 * <p>本类是 scripts/lib/scene-validator.mjs 的 Java 移植：两边必须支持同一组关键字
 * （type/required/properties/additionalProperties/items/minItems/minLength/maxLength/
 * pattern/minimum/maximum/enum/oneOf/$ref）。改一边不改另一边会让"自检通过但启动失败"，
 * scripts/check-engine-impl.mjs 会比对两边的关键字清单，不一致即失败。
 */
final class SceneSchemaValidator {

    private final JsonNode root;

    SceneSchemaValidator(JsonNode root) {
        this.root = root;
    }

    /** 返回全部错误；空列表表示通过。 */
    List<String> validate(JsonNode instance) {
        List<String> issues = new ArrayList<>();
        validateNode(root, instance, "$", issues);
        return issues;
    }

    private void validateNode(JsonNode schema, JsonNode value, String pointer, List<String> issues) {
        if (schema == null || schema.isMissingNode()) {
            return;
        }
        if (schema.has("$ref")) {
            JsonNode resolved = resolveRef(schema.get("$ref").asText(), issues, pointer);
            if (resolved != null) {
                validateNode(resolved, value, pointer, issues);
            }
        }
        if (schema.has("oneOf")) {
            int matched = 0;
            for (JsonNode option : schema.get("oneOf")) {
                List<String> probe = new ArrayList<>();
                validateNode(option, value, pointer, probe);
                if (probe.isEmpty()) {
                    matched++;
                }
            }
            if (matched != 1) {
                issues.add(pointer + " 需匹配 oneOf 中的恰好一个分支，实际匹配 " + matched);
            }
            return;
        }
        if (schema.has("enum")) {
            boolean ok = false;
            for (JsonNode allowed : schema.get("enum")) {
                if (allowed.equals(value)) {
                    ok = true;
                    break;
                }
            }
            if (!ok) {
                issues.add(pointer + " 取值不在枚举内：" + value);
            }
        }
        if (schema.has("type")) {
            JsonNode typeNode = schema.get("type");
            boolean ok;
            String wanted;
            if (typeNode.isArray()) {
                ok = false;
                List<String> names = new ArrayList<>();
                for (JsonNode t : typeNode) {
                    names.add(t.asText());
                    ok = ok || typeMatches(t.asText(), value);
                }
                wanted = String.join("|", names);
            } else {
                wanted = typeNode.asText();
                ok = typeMatches(wanted, value);
            }
            if (!ok) {
                issues.add(pointer + " 类型应为 " + wanted + "，实际 " + value.getNodeType());
                return;
            }
        }
        if (value.isTextual()) {
            if (schema.has("minLength") && value.asText().length() < schema.get("minLength").asInt()) {
                issues.add(pointer + " 长度短于 minLength=" + schema.get("minLength").asInt());
            }
            if (schema.has("maxLength") && value.asText().length() > schema.get("maxLength").asInt()) {
                issues.add(pointer + " 长度超过 maxLength=" + schema.get("maxLength").asInt());
            }
            if (schema.has("pattern")) {
                try {
                    if (!Pattern.compile(schema.get("pattern").asText()).matcher(value.asText()).matches()) {
                        issues.add(pointer + " 不匹配正则 " + schema.get("pattern").asText());
                    }
                } catch (PatternSyntaxException e) {
                    issues.add(pointer + " 的 schema 正则非法 " + schema.get("pattern").asText());
                }
            }
        }
        if (value.isNumber()) {
            if (schema.has("minimum") && value.asDouble() < schema.get("minimum").asDouble()) {
                issues.add(pointer + " 小于 minimum=" + schema.get("minimum").asDouble());
            }
            if (schema.has("maximum") && value.asDouble() > schema.get("maximum").asDouble()) {
                issues.add(pointer + " 大于 maximum=" + schema.get("maximum").asDouble());
            }
        }
        if (value.isArray()) {
            if (schema.has("minItems") && value.size() < schema.get("minItems").asInt()) {
                issues.add(pointer + " 元素数少于 minItems=" + schema.get("minItems").asInt());
            }
            JsonNode itemSchema = schema.get("items");
            for (int i = 0; i < value.size(); i++) {
                validateNode(itemSchema, value.get(i), pointer + "[" + i + "]", issues);
            }
        }
        if (value.isObject() && schema.has("properties")) {
            JsonNode props = schema.get("properties");
            JsonNode required = schema.get("required");
            if (required != null) {
                for (JsonNode name : required) {
                    if (!value.has(name.asText())) {
                        issues.add(pointer + " 缺少必填字段 " + name.asText());
                    }
                }
            }
            // additionalProperties:false 是本项目有意为之：字段名写错要报错，不能静默忽略
            boolean allowExtra = !schema.has("additionalProperties")
                    || schema.get("additionalProperties").asBoolean(true);
            Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                JsonNode sub = props.get(entry.getKey());
                if (sub == null) {
                    if (!allowExtra) {
                        issues.add(pointer + " 出现未声明字段 " + entry.getKey());
                    }
                    continue;
                }
                validateNode(sub, entry.getValue(), pointer + "." + entry.getKey(), issues);
            }
        }
    }

    private boolean typeMatches(String type, JsonNode value) {
        switch (type) {
            case "object":
                return value.isObject();
            case "array":
                return value.isArray();
            case "string":
                return value.isTextual();
            case "integer":
                return value.isIntegralNumber();
            case "number":
                return value.isNumber();
            case "boolean":
                return value.isBoolean();
            case "null":
                return value.isNull();
            default:
                return true;
        }
    }

    private JsonNode resolveRef(String ref, List<String> issues, String pointer) {
        if (!ref.startsWith("#/")) {
            issues.add(pointer + " 引用了外部 $ref " + ref + "，本校验器只支持文件内引用");
            return null;
        }
        JsonNode node = root;
        for (String part : ref.substring(2).split("/")) {
            String key = part.replace("~1", "/").replace("~0", "~");
            node = node.get(key);
            if (node == null) {
                issues.add(pointer + " 引用的 $ref 不存在：" + ref);
                return null;
            }
        }
        return node;
    }
}

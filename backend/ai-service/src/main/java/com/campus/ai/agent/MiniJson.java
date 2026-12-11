package com.campus.ai.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型单行 JSON 的极简解析器。
 *
 * <h3>为什么不直接用 Jackson</h3>
 * 不是为了省依赖，而是为了控制「解析失败时的行为」。小模型输出的 JSON 经常带毛病：
 * 少引号、多逗号、单引号当双引号、字符串里没转义的换行。Jackson 遇到这些一律抛异常，
 * 而这里需要的是「能救则救，救不了就明确告诉调用方解析失败」——编排层据此回喂重试，
 * 而不是让整轮编排因为一次格式抖动就崩掉。
 *
 * <h3>边界</h3>
 * 只支持对象、数组、字符串、数字、true/false/null。不做嵌套深度保护之外的任何容错猜测：
 * 不补引号、不猜字段名、不把裸词当字符串。宁可解析失败，也不要把模型的笔误
 * 悄悄解释成另一个字段——那等于替模型编参数。
 */
final class MiniJson {

    private MiniJson() {
    }

    static Map<String, Object> parseObject(String s) {
        Object v = parse(s);
        if (!(v instanceof Map)) {
            throw new IllegalArgumentException("顶层不是对象");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) v;
        return m;
    }

    static Object parse(String s) {
        P p = new P(s);
        p.ws();
        Object v = p.value();
        p.ws();
        if (p.i < p.s.length()) {
            throw new IllegalArgumentException("尾部有多余内容");
        }
        return v;
    }

    private static final class P {
        final String s;
        int i;

        P(String s) {
            this.s = s;
        }

        void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        Object value() {
            if (i >= s.length()) {
                throw new IllegalArgumentException("意外结束");
            }
            char c = s.charAt(i);
            switch (c) {
                case '{':
                    return object();
                case '[':
                    return array();
                case '"':
                    return string();
                case 't':
                    expect("true");
                    return Boolean.TRUE;
                case 'f':
                    expect("false");
                    return Boolean.FALSE;
                case 'n':
                    expect("null");
                    return null;
                default:
                    return number();
            }
        }

        void expect(String lit) {
            if (!s.startsWith(lit, i)) {
                throw new IllegalArgumentException("期望 " + lit);
            }
            i += lit.length();
        }

        Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++; // {
            ws();
            if (i < s.length() && s.charAt(i) == '}') {
                i++;
                return m;
            }
            while (true) {
                ws();
                // 容忍对象开头的多余逗号（模型常见笔误），但不猜字段名
                while (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    ws();
                }
                if (i < s.length() && s.charAt(i) == '}') {
                    i++;
                    return m;
                }
                if (i >= s.length() || s.charAt(i) != '"') {
                    throw new IllegalArgumentException("期望字段名");
                }
                String k = string();
                ws();
                if (i >= s.length() || s.charAt(i) != ':') {
                    throw new IllegalArgumentException("期望冒号");
                }
                i++;
                ws();
                m.put(k, value());
                ws();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == '}') {
                    i++;
                    return m;
                }
                throw new IllegalArgumentException("对象未闭合");
            }
        }

        List<Object> array() {
            List<Object> list = new ArrayList<>();
            i++; // [
            ws();
            if (i < s.length() && s.charAt(i) == ']') {
                i++;
                return list;
            }
            while (true) {
                ws();
                list.add(value());
                ws();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == ']') {
                    i++;
                    return list;
                }
                throw new IllegalArgumentException("数组未闭合");
            }
        }

        String string() {
            StringBuilder sb = new StringBuilder();
            i++; // "
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (i >= s.length()) {
                        throw new IllegalArgumentException("转义未完成");
                    }
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n': sb.append('\n'); break;
                        case 't': sb.append('\t'); break;
                        case 'r': sb.append('\r'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'u':
                            if (i + 4 > s.length()) {
                                throw new IllegalArgumentException("\\u 未完成");
                            }
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                            break;
                        default: sb.append(e);
                    }
                    continue;
                }
                // 单引号当字符串引号是模型常见笔误；这里不认，遇到就按未闭合处理
                sb.append(c);
            }
            throw new IllegalArgumentException("字符串未闭合");
        }

        Object number() {
            int st = i;
            if (i < s.length() && (s.charAt(i) == '-' || s.charAt(i) == '+')) {
                i++;
            }
            while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.'
                    || s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                i++;
            }
            if (st == i) {
                throw new IllegalArgumentException("不是数字");
            }
            String num = s.substring(st, i);
            try {
                if (num.contains(".") || num.contains("e") || num.contains("E")) {
                    return Double.parseDouble(num);
                }
                return Long.parseLong(num);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("数字格式错误：" + num);
            }
        }
    }
}

package com.campus.graph.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 指标与规则表达式的求值器（配置里 {@code expression} 字段的唯一执行入口）。
 *
 * <p>支持范围有意收窄：数字、标识符、+ - * / 、比较、逻辑与或、括号、min/max。
 * 不支持函数定义、属性访问、字符串——表达式能力一旦放开，配置就变成一门没有调试器的
 * 脚本语言，出错时无法定位、也无法做静态校验。
 *
 * <p>标识符取不到值时抛异常而不是当 0：把缺失当 0 会让"新用户没数据"被判成"流失风险高"。
 */
public final class SceneExpression {

    private final String source;
    private final List<Token> tokens;
    private int pos;

    private SceneExpression(String source, List<Token> tokens) {
        this.source = source;
        this.tokens = tokens;
    }

    public static SceneExpression compile(String source) {
        if (source == null || source.isBlank()) {
            throw new SceneConfigException("表达式为空");
        }
        return new SceneExpression(source, tokenize(source));
    }

    /** 求值。resolver 负责把标识符映射为数值，取不到应返回 null 由本类报错。 */
    public double evaluate(Function<String, Double> resolver) {
        pos = 0;
        double value = parseOr(resolver);
        if (pos != tokens.size()) {
            throw new SceneConfigException("表达式 '" + source + "' 在第 " + pos + " 个记号后多余内容");
        }
        return value;
    }

    /** 布尔求值：比较与逻辑运算的结果。 */
    public boolean test(Function<String, Double> resolver) {
        return evaluate(resolver) != 0d;
    }

    public List<String> identifiers() {
        List<String> out = new ArrayList<>();
        for (Token t : tokens) {
            if (t.kind == Kind.IDENT && !out.contains(t.text)) {
                out.add(t.text);
            }
        }
        return out;
    }

    private double parseOr(Function<String, Double> r) {
        double left = parseAnd(r);
        while (match("||")) {
            double right = parseAnd(r);
            left = (left != 0d || right != 0d) ? 1d : 0d;
        }
        return left;
    }

    private double parseAnd(Function<String, Double> r) {
        double left = parseComparison(r);
        while (match("&&")) {
            double right = parseComparison(r);
            left = (left != 0d && right != 0d) ? 1d : 0d;
        }
        return left;
    }

    private double parseComparison(Function<String, Double> r) {
        double left = parseAdditive(r);
        for (String op : new String[]{"<=", ">=", "==", "!=", "<", ">"}) {
            if (match(op)) {
                double right = parseAdditive(r);
                boolean ok = switch (op) {
                    case "<=" -> left <= right;
                    case ">=" -> left >= right;
                    case "==" -> Math.abs(left - right) < 1e-9;
                    case "!=" -> Math.abs(left - right) >= 1e-9;
                    case "<" -> left < right;
                    default -> left > right;
                };
                return ok ? 1d : 0d;
            }
        }
        return left;
    }

    private double parseAdditive(Function<String, Double> r) {
        double left = parseMultiplicative(r);
        while (true) {
            if (match("+")) {
                left += parseMultiplicative(r);
            } else if (match("-")) {
                left -= parseMultiplicative(r);
            } else {
                return left;
            }
        }
    }

    private double parseMultiplicative(Function<String, Double> r) {
        double left = parseUnary(r);
        while (true) {
            if (match("*")) {
                left *= parseUnary(r);
            } else if (match("/")) {
                double divisor = parseUnary(r);
                if (Math.abs(divisor) < 1e-12) {
                    throw new SceneConfigException("表达式 '" + source + "' 出现除零");
                }
                left /= divisor;
            } else {
                return left;
            }
        }
    }

    private double parseUnary(Function<String, Double> r) {
        if (match("-")) {
            return -parseUnary(r);
        }
        if (match("+")) {
            return parseUnary(r);
        }
        return parsePrimary(r);
    }

    private double parsePrimary(Function<String, Double> r) {
        Token t = peek();
        if (t == null) {
            throw new SceneConfigException("表达式 '" + source + "' 提前结束");
        }
        if (t.kind == Kind.NUMBER) {
            pos++;
            return Double.parseDouble(t.text);
        }
        if (t.kind == Kind.IDENT) {
            pos++;
            if (match("(")) {
                if (!"min".equals(t.text) && !"max".equals(t.text)) {
                    throw new SceneConfigException("表达式 '" + source + "' 用了不支持的函数 " + t.text);
                }
                double a = parseOr(r);
                expect(",", t.text);
                double b = parseOr(r);
                expect(")", t.text);
                return "min".equals(t.text) ? Math.min(a, b) : Math.max(a, b);
            }
            Double value = r.apply(t.text);
            if (value == null) {
                throw new SceneConfigException("表达式 '" + source + "' 引用的变量 " + t.text + " 无值");
            }
            return value;
        }
        if (match("(")) {
            double inner = parseOr(r);
            expect(")", "(");
            return inner;
        }
        throw new SceneConfigException("表达式 '" + source + "' 在 " + t.text + " 处无法解析");
    }

    private Token peek() {
        return pos < tokens.size() ? tokens.get(pos) : null;
    }

    private boolean match(String text) {
        Token t = peek();
        if (t != null && t.text.equals(text)) {
            pos++;
            return true;
        }
        return false;
    }

    private void expect(String text, String context) {
        if (!match(text)) {
            throw new SceneConfigException("表达式 '" + source + "' 在 " + context + " 后缺少 " + text);
        }
    }

    private enum Kind { NUMBER, IDENT, OP }

    private record Token(Kind kind, String text) {
    }

    private static List<Token> tokenize(String source) {
        List<Token> out = new ArrayList<>();
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (Character.isDigit(c) || (c == '.' && i + 1 < source.length() && Character.isDigit(source.charAt(i + 1)))) {
                int start = i;
                while (i < source.length() && (Character.isDigit(source.charAt(i)) || source.charAt(i) == '.')) {
                    i++;
                }
                out.add(new Token(Kind.NUMBER, source.substring(start, i)));
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < source.length() && (Character.isLetterOrDigit(source.charAt(i)) || source.charAt(i) == '_')) {
                    i++;
                }
                out.add(new Token(Kind.IDENT, source.substring(start, i)));
                continue;
            }
            String two = i + 1 < source.length() ? source.substring(i, i + 2) : "";
            if (List.of("<=", ">=", "==", "!=", "&&", "||").contains(two)) {
                out.add(new Token(Kind.OP, two));
                i += 2;
                continue;
            }
            if ("+-*/()<>,!".indexOf(c) >= 0) {
                out.add(new Token(Kind.OP, String.valueOf(c)));
                i++;
                continue;
            }
            throw new SceneConfigException("表达式含非法字符 '" + c + "'：" + source);
        }
        return out;
    }
}

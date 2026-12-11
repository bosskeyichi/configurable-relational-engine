package com.campus.ai.nlp;

import java.time.Instant;

/**
 * 中文时间表达式的解析结果（项目负责人确认 G-01）。
 *
 * <p>三态而不是"命中/未命中"：
 * <ul>
 *   <li>{@link Status#RESOLVED} 起止时刻都确定，可直接查询；</li>
 *   <li>{@link Status#CLARIFY} 文法像时间但指代不明（"那天""上次"），
 *       要把问题交回用户，不能替用户猜；</li>
 *   <li>{@link Status#UNSUPPORTED} 完全不含时间表达，调用方用自己的默认窗口。</li>
 * </ul>
 *
 * <p><b>为什么 CLARIFY 不能退化成 UNSUPPORTED</b>：用户说"上次那单"时按默认窗口查，
 * 会返回一个看似合理、实际答非所问的结果。用户无法从答案里看出系统猜错了，
 * 而问一句"您指哪一次"用户还能纠正。前者是静默错误，后者是可恢复的交互。
 */
public record TimeParseResult(
        Status status,
        Instant from,
        Instant to,
        String matchedText,
        String ruleCode,
        String clarifyQuestion) {

    public enum Status {
        RESOLVED,
        CLARIFY,
        UNSUPPORTED
    }

    public TimeParseResult {
        if (status == Status.RESOLVED && (from == null || to == null)) {
            throw new IllegalArgumentException("RESOLVED 必须给出起止时刻");
        }
        if (status == Status.CLARIFY && (clarifyQuestion == null || clarifyQuestion.isBlank())) {
            throw new IllegalArgumentException("CLARIFY 必须给出澄清问题，否则前端无法展示");
        }
    }

    public static TimeParseResult resolved(Instant from, Instant to, String matchedText, String ruleCode) {
        return new TimeParseResult(Status.RESOLVED, from, to, matchedText, ruleCode, null);
    }

    public static TimeParseResult clarify(String matchedText, String ruleCode, String question) {
        return new TimeParseResult(Status.CLARIFY, null, null, matchedText, ruleCode, question);
    }

    public static TimeParseResult unsupported(String text) {
        return new TimeParseResult(Status.UNSUPPORTED, null, null, text, null, null);
    }

    public boolean isResolved() {
        return status == Status.RESOLVED;
    }
}

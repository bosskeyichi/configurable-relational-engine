package com.campus.ai.nlp;

import java.time.Instant;
import java.time.ZoneId;

/**
 * 自然语言时间解析器（项目负责人确认 G-01）。
 *
 * <p>为什么单独抽一层：时间表达式散落在三类调用方（问答的"上周三"、审计的"最近 7 天"、
 * 轨迹的"昨晚 8 点"）。每处各写一套正则，三处对"上周三"的理解迟早不一致——
 * 而这种不一致不报错，只会让同一句话在不同页面查出不同结果。
 *
 * <p>实现约束：
 * <ul>
 *   <li>基准时刻由调用方传入，<b>不读系统时钟</b>。否则同一个用例跑两次结果不同，
 *       跨天回归会莫名其妙变红；</li>
 *   <li>解析不出明确区间时返回 {@link TimeParseResult.Status#CLARIFY} 或
 *       {@link TimeParseResult.Status#UNSUPPORTED}，<b>不返回猜测值</b>。</li>
 * </ul>
 */
public interface NaturalTimeParser {

    /**
     * 解析一段文本里的时间表达。
     *
     * @param text   用户原始文本片段，如"上周三下午三点"
     * @param anchor 解析基准时刻，"昨天""上周"都相对它计算
     * @param zone   时区，场景默认 Asia/Shanghai
     */
    TimeParseResult parse(String text, Instant anchor, ZoneId zone);
}

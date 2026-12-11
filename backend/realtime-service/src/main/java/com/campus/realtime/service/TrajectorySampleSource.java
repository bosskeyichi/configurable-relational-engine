package com.campus.realtime.service;

import com.campus.realtime.core.rule.TrajectorySample;

import java.time.Instant;
import java.util.List;

/**
 * 轨迹采样点来源（按时间窗重跑的唯一输入）。
 *
 * <p><b>为什么默认实现是空而不是"造一批点"</b>：重跑的结论是告警，告警会进
 * {@code warning_event} 并推到运营手上。用编造的点算出来的异常比"没有数据"危害大得多——
 * 前者看起来像真实发现，后者只是功能未就绪。所以没有真实来源时，本接口返回空，
 * 重跑如实报告 {@code scanned=0}、不产出任何告警。
 *
 * <p><b>为什么是接口而不是直接读某张表</b>：位置数据的真实归属方是位置源与图侧
 * （{@code POSITION_REPORT} 事件把 lng/lat 写到 Courier 节点属性上），本服务没有轨迹时序表，
 * 也不该为了重跑去复制一份。接真实来源时换一个实现即可，重跑判定逻辑一行不用改。
 *
 * <p>两条读取口径分开而不是"load 返回 Map"：
 * <ul>
 *   <li>{@link #subjectIds} 决定"要算谁"，没有它就只能靠调用方传 subjectIds；</li>
 *   <li>{@link #load} 只负责取一个人的点，实现方不必为了分页/分批把全部主体一次性读进内存。</li>
 * </ul>
 */
public interface TrajectorySampleSource {

    /** 来源类型标识：none / memory / graph / position-store。 */
    String kind();

    /** 窗口内出现过的主体 id 列表。取不到时返回空列表，不抛异常。 */
    List<String> subjectIds(Instant from, Instant to);

    /** 取某主体在窗口内的采样点。无数据返回空列表；顺序不要求，重跑内部会排序。 */
    List<TrajectorySample> load(String subjectId, Instant from, Instant to);

    /**
     * 空来源：什么都没接上时的默认实现。
     *
     * <p>与 {@code EventPayloadSource.empty()} 同一套思路——把"能力缺失"表达成一个
     * 合法的、可断言的对象，而不是 null 让调用方到处判空。
     */
    static TrajectorySampleSource empty() {
        return new TrajectorySampleSource() {
            @Override
            public String kind() {
                return "none";
            }

            @Override
            public List<String> subjectIds(Instant from, Instant to) {
                return List.of();
            }

            @Override
            public List<TrajectorySample> load(String subjectId, Instant from, Instant to) {
                return List.of();
            }
        };
    }
}

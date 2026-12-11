package com.campus.graph.position;

import java.util.Map;

/**
 * 事件分派口。位置链路只认"事件 key + 载荷"，具体怎么落图由事件执行器实现。
 *
 * <p>为什么不直接引用执行器类：位置源与事件执行器是两条独立的实现线，
 * 直接耦合会让任一方的重构都要动另一方。这里只留一个函数式接口，
 * 装配层写一行 lambda 即可接上，测试里也能用假实现验证链路而不启动图存储。
 */
@FunctionalInterface
public interface PositionEventDispatcher {

    /**
     * 分派一条场景事件。
     *
     * @param eventTypeKey 场景配置里的事件 key，如 POSITION_REPORT
     * @param payload      载荷，字段名与场景配置的 payload 声明一致
     */
    void dispatch(String eventTypeKey, Map<String, Object> payload);
}

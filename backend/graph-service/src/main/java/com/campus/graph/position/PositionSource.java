package com.campus.graph.position;

import java.util.List;
import java.util.function.Consumer;

/**
 * 位置源。取数只有两条路：拉取增量与订阅推送。
 *
 * <p>为什么不让实现类抛受检异常：位置源是外部依赖，不可用是常态而不是异常路径。
 * 不可用时返回空列表并记 WARN，由上层按"定位失联"规则处理——把断流当异常抛出去，
 * 会让一次网络抖动升级成整条位置链路的中断。
 */
public interface PositionSource {

    /** 位置源类型标识：simulate / amap / custom */
    String kind();

    /** 拉取增量，最多 batchSize 条；无新数据返回空列表 */
    List<PositionFix> poll(int batchSize);

    /** 订阅推送；默认实现包装 poll 起一个定时任务，真实实现可用长连接 */
    default void subscribe(Consumer<PositionFix> handler) {
        throw new UnsupportedOperationException(kind() + " 不支持推送，请用 poll");
    }

    /** 健康状态，供状态位展示；返回 false 表示当前取不到数，不代表进程异常 */
    boolean available();
}

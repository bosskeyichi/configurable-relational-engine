package com.campus.graph.engine;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 接单闭环的状态机（docs/第四轮设计与候选落实.md §2.2）。
 *
 * <pre>
 * published --TASK_ACCEPTED--> accepted --TASK_COMPLETED--> completed
 *     |                            |
 *     +------TASK_CANCELLED--------+--> cancelled
 * </pre>
 *
 * <p>为什么写在代码里而不是场景配置里：配置的顶层字段由 schema 固定，加"迁移表"要动 schema；
 * 而状态迁移属于流程结构，与 §3.1「关系名不进配置」是同一个取舍——配置化之后"改错一个字段
 * 就接不了单"的故障比写在代码里难排查得多。这里的四态与四个事件名与 service-dispatch 配置
 * 逐字对应，改名要两边一起改，由场景包自检兜底。
 *
 * <p>只做判定，不碰存储：这样状态机可以单独测，不必每次构造场景与执行器。
 */
public final class OrderLifecycle {

    /** 任务当前状态的属性名，与 service-dispatch.json 的 attributes[].key 一致 */
    public static final String STATUS_KEY = "status";

    public static final String PUBLISHED = "published";
    public static final String ACCEPTED = "accepted";
    public static final String COMPLETED = "completed";
    public static final String CANCELLED = "cancelled";

    /** 空串代表"任务还没有状态"（首次发布） */
    private static final String NONE = "";

    /**
     * 每个事件允许的起始状态。
     *
     * <p>发布允许从"无状态"出发：首次投递时任务节点还不存在，没有 status 可读。
     * 也允许从 published 出发，但那条重复投递会先被幂等键吞掉，走到这里说明幂等键不同
     * （例如换了 occurredAt），此时按"重新发布"处理不写坏数据。
     */
    private static final Map<String, Set<String>> ALLOWED_FROM = new LinkedHashMap<>();

    static {
        ALLOWED_FROM.put("TASK_PUBLISHED", Set.of(NONE, PUBLISHED));
        ALLOWED_FROM.put("TASK_ACCEPTED", Set.of(PUBLISHED));
        ALLOWED_FROM.put("TASK_COMPLETED", Set.of(ACCEPTED));
        ALLOWED_FROM.put("TASK_CANCELLED", Set.of(PUBLISHED, ACCEPTED));
    }

    /** 状态机覆盖的事件与其目标状态。事件不在表里表示不受状态机约束。 */
    private static final Map<String, String> TARGET = new LinkedHashMap<>();

    static {
        TARGET.put("TASK_PUBLISHED", PUBLISHED);
        TARGET.put("TASK_ACCEPTED", ACCEPTED);
        TARGET.put("TASK_COMPLETED", COMPLETED);
        TARGET.put("TASK_CANCELLED", CANCELLED);
    }

    /** 终态：再收到任何状态事件都拒收，重复投递由幂等键先吞掉。 */
    private static final Set<String> TERMINAL = new LinkedHashSet<>(Set.of(COMPLETED, CANCELLED));

    private OrderLifecycle() {
    }

    /** 事件是否受状态机约束。 */
    public static boolean covers(String eventType) {
        return TARGET.containsKey(eventType);
    }

    /** 事件执行成功后任务应处于的状态；事件不受约束时返回空。 */
    public static Optional<String> targetStatus(String eventType) {
        return Optional.ofNullable(TARGET.get(eventType));
    }

    /** 归一到空串：null 与空白都表示"没有状态"。 */
    public static String normalize(String status) {
        return status == null || status.isBlank() ? NONE : status.trim();
    }

    /** 该事件能否从当前状态出发。 */
    public static boolean allows(String eventType, String currentStatus) {
        Set<String> from = ALLOWED_FROM.get(eventType);
        if (from == null) {
            return true;
        }
        return from.contains(normalize(currentStatus));
    }

    public static boolean isTerminal(String status) {
        return TERMINAL.contains(normalize(status));
    }

    /**
     * 校验迁移，不合法直接拒收。
     *
     * <p>拒收而不是静默忽略：静默忽略会让人以为接单成功，等到结算才发现没接上。
     * 消息里必须带当前状态与允许的前置状态——只说"不允许"等于让调用方自己猜。
     *
     * @throws BizException 40001，消息含当前状态与允许的下一步
     */
    public static void check(String eventType, String currentStatus, String taskGid) {
        if (!covers(eventType) || allows(eventType, currentStatus)) {
            return;
        }
        String current = normalize(currentStatus);
        String now = current.isEmpty() ? "未发布" : current;
        String hint;
        if (isTerminal(current)) {
            hint = now + " 是终态，不接受任何后续事件";
        } else {
            hint = "只接受来自 " + String.join("/", ALLOWED_FROM.getOrDefault(eventType, Set.of()));
        }
        throw new BizException(ErrorCode.PARAM_INVALID,
                "任务 " + taskGid + " 当前 " + now + "，不接受 " + eventType + "（" + hint + "）");
    }
}

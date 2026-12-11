package com.campus.graph.service;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.dao.GraphStore;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.GraphIds;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.OrderLifecycle;
import com.campus.graph.engine.SceneEffectExecutor;
import com.campus.graph.engine.SceneModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 场景事件的统一入口：先校验状态迁移，再交给 {@link SceneEffectExecutor} 写图
 * （docs/第四轮设计与候选落实.md §2.4）。
 *
 * <p>为什么必须有这一层：执行器只负责"把 effect 翻译成图写入"，它不知道
 * {@code status} 是状态机而不是普通属性。少了这层校验，已取消的任务能被接单、
 * 没接单的任务能被完成，而这两条在图上都会留下看起来正常的数据。
 *
 * <p>校验放在执行器之外而不是塞进执行器的 switch 里：执行器要对三个场景通用，
 * 接单状态机只属于 service-dispatch。塞进去等于让通用内核认识业务状态名。
 *
 * <p>并发：同一任务的读状态→校验→写图必须串行，否则两个接单者能同时通过
 * "当前是 published" 的判断。这里用按任务分段的进程内锁。它只保证单实例内串行，
 * 多实例部署要靠上游按 taskId 分区投递（Kafka 同 key 同分区），这一点写进
 * docs 的已知限制，不假装它是分布式锁。
 */
@Service
public class SceneEventIngestService {

    private static final Logger log = LoggerFactory.getLogger(SceneEventIngestService.class);

    /** 接单场景里任务实体的 key，与 service-dispatch.json 的 entityTypes[].key 一致 */
    /* 订单实体在各场景包里的 key 不一致：dispatch 叫 task，errand 叫 errand。
     * 早先写死 "task"，切到跑腿场景后状态查询恒返回 null——
     * 因为 entityByKey("task") 找不到，直接 return null。
     * 用户看到的是「发布成功了但状态还是未发布」。
     *
     * 现在按候选顺序查找，第一个在场景里存在的就用它。 */
    private static final List<String> ORDER_ENTITY_KEYS =
            List.of("task", "errand", "order", "booking");

    /** 在当前场景里定位「订单」实体；找不到返回 null。 */
    private static SceneModel.EntityTypeDef orderEntity(SceneModel scene) {
        if (scene == null) {
            return null;
        }
        for (String key : ORDER_ENTITY_KEYS) {
            SceneModel.EntityTypeDef def = scene.entityByKey(key).orElse(null);
            if (def != null) {
                return def;
            }
        }
        return null;
    }

    /** 按任务 id 分段加锁的槽位数。固定 64 段，避免每个任务一个锁对象把内存撑大。 */
    private static final int LOCK_STRIPES = 64;

    private final GraphSceneTypes sceneTypes;
    private final GraphStore graphStore;
    private final Object[] locks = new Object[LOCK_STRIPES];
    /** 执行器按场景惰性重建：热切换后旧执行器解释的是旧配置 */
    private volatile SceneEffectExecutor executor;
    private volatile SceneModel executorScene;

    public SceneEventIngestService(GraphSceneTypes sceneTypes, GraphStore graphStore) {
        this.sceneTypes = sceneTypes;
        this.graphStore = graphStore;
        for (int i = 0; i < LOCK_STRIPES; i++) {
            locks[i] = new Object();
        }
    }

    /**
     * 投递一条场景事件。
     *
     * @param eventTypeKey 配置里 eventTypes[].key
     * @param payload      事件体，effects 的 $.path 从这里取值
     * @throws BizException 40001 状态迁移非法或载荷缺字段
     */
    public SceneEffectExecutor.ExecutionResult ingest(String eventTypeKey, Map<String, Object> payload) {
        SceneModel scene = scene();
        if (scene == null) {
            throw new BizException(ErrorCode.GRAPH_NOT_READY, "场景配置尚未加载");
        }
        if (!OrderLifecycle.covers(eventTypeKey)) {
            return executor(scene).execute(eventTypeKey, payload);
        }
        String taskRaw = taskRawId(payload);
        synchronized (lockFor(taskRaw)) {
            SceneModel.EntityTypeDef taskEntity = orderEntity(scene);
            if (taskEntity == null) {
                // 场景声明了接单事件却没有 task 实体：配置自相矛盾，直接拒绝而不是猜
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "场景 " + scene.sceneId() + " 未声明订单实体（task/errand/order），无法校验接单状态");
            }
            GraphTypeRef taskType = com.campus.graph.domain.SceneTypeRef.of(taskEntity);
            Object statusRaw = graphStore.nodeProps(taskType, taskRaw).get(OrderLifecycle.STATUS_KEY);
            String current = OrderLifecycle.normalize(statusRaw == null ? null : String.valueOf(statusRaw));
            String taskGid = taskType.globalId(taskRaw);
            // 发布是"建点"事件，节点还不存在不算错；其余三个事件必须先去重前缀再判
            OrderLifecycle.check(eventTypeKey, current, taskGid);
            SceneEffectExecutor.ExecutionResult result = executor(scene).execute(eventTypeKey, payload);
            log.info("接单事件 {} 任务 {} 状态 {} -> {} 写入 {} 条",
                    eventTypeKey, taskGid, current.isEmpty() ? "未发布" : current,
                    OrderLifecycle.targetStatus(eventTypeKey).orElse("-"), result.writesCommitted());
            return result;
        }
    }

    /** 只校验不执行：供调用方在真正投递前预判，避免为了看报错写半条数据。 */
    public void assertAcceptable(String eventTypeKey, String taskId) {
        SceneModel scene = scene();
        if (scene == null || !OrderLifecycle.covers(eventTypeKey)) {
            return;
        }
        SceneModel.EntityTypeDef taskEntity = orderEntity(scene);
        if (taskEntity == null) {
            return;
        }
        GraphTypeRef taskType = com.campus.graph.domain.SceneTypeRef.of(taskEntity);
        String raw = rawId(taskId);
        Object statusRaw = graphStore.nodeProps(taskType, raw).get(OrderLifecycle.STATUS_KEY);
        String current = OrderLifecycle.normalize(statusRaw == null ? null : String.valueOf(statusRaw));
        OrderLifecycle.check(eventTypeKey, current, taskType.globalId(raw));
    }

    /** 任务当前状态；没有节点或没有状态时返回 null，供读侧区分"没见过"与"有值"。 */
    public String currentTaskStatus(String taskId) {
        SceneModel scene = scene();
        if (scene == null) {
            return null;
        }
        SceneModel.EntityTypeDef taskEntity = orderEntity(scene);
        if (taskEntity == null) {
            return null;
        }
        GraphTypeRef taskType = com.campus.graph.domain.SceneTypeRef.of(taskEntity);
        Object status = graphStore.nodeProps(taskType, rawId(taskId)).get(OrderLifecycle.STATUS_KEY);
        return status == null ? null : String.valueOf(status);
    }

    /** 任务是否还开放接单（等于 published）。匹配侧据此过滤候选池。 */
    public boolean taskOpen(String taskId) {
        return OrderLifecycle.PUBLISHED.equals(currentTaskStatus(taskId));
    }

    private SceneModel scene() {
        return sceneTypes == null ? null : sceneTypes.sceneOrNull();
    }

    private SceneEffectExecutor executor(SceneModel scene) {
        SceneEffectExecutor current = executor;
        if (current != null && executorScene == scene) {
            return current;
        }
        synchronized (this) {
            if (executor == null || executorScene != scene) {
                executor = new SceneEffectExecutor(scene, graphStore);
                executorScene = scene;
            }
            return executor;
        }
    }

    private Object lockFor(String taskRaw) {
        int hash = taskRaw == null ? 0 : taskRaw.hashCode();
        return locks[Math.floorMod(hash, LOCK_STRIPES)];
    }

    /** 事件载荷里的任务 id；缺失直接拒收，不带默认值去猜。 */
    private static String taskRawId(Map<String, Object> payload) {
        Object value = payload == null ? null : payload.get("taskId");
        if (value == null || String.valueOf(value).isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "事件载荷缺少 taskId，无法校验接单状态");
        }
        return rawId(String.valueOf(value));
    }

    /** 接受 TK:9001 与 9001 两种写法，存储层按业务主键定位。 */
    static String rawId(String id) {
        if (id == null) {
            return null;
        }
        String tenantFree = GraphIds.stripTenant(id);
        int idx = tenantFree.indexOf(':');
        return (idx < 0 ? id : id.substring(idx + 1)).trim();
    }
}

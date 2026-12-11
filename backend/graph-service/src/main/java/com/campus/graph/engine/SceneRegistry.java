package com.campus.graph.engine;

import com.campus.graph.engine.SceneModel.EntityTypeDef;
import com.campus.graph.engine.SceneModel.RelationTypeDef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * 场景注册表：持有当前生效的场景，负责热切换与回滚。
 *
 * <p>单租户一份实例。租户是部署维度，跨租户共享同一个注册表会让"切了 A 客户的场景，
 * B 客户的请求跟着变"这种事变成可能，所以物理隔离（进程内分片见 {@link TenantSceneRegistry}）。
 *
 * <p>切换语义：
 * <ul>
 *   <li>新配置先完整加载校验，通过后才换引用；失败保持旧版本继续服务。</li>
 *   <li>换引用是 volatile 赋值，读方无锁；并发请求各自读到的要么全是旧版、要么全是新版，
 *       不会读到半个配置。</li>
 *   <li><b>同内容切换是空操作</b>：目标配置的字节指纹与当前生效版本相同时，不改引用、
 *       不记审计、不动 previous。理由见 {@link #switchScene} 的注释。</li>
 *   <li>保留 previousVersion 供一键回滚。</li>
 *   <li>修改实体/关系 key 不允许热切换——这些值已经落进图库，改了会让存量数据变成孤儿。
 *       变更必须走"新增类型 + 离线迁移 + 停用旧类型"，此时只能重启服务。</li>
 * </ul>
 */
public class SceneRegistry {

    private static final Logger log = LoggerFactory.getLogger(SceneRegistry.class);

    private final String tenantId;
    private final SceneConfigLoader loader;
    private final List<SwitchRecord> audit = new ArrayList<>();
    /**
     * 清图钩子：热切换时清掉旧场景的节点。
     *
     * <p>为什么用函数式接口而不是直接注入 GraphBulkLoadService：
     * SceneRegistry 是纯配置层（只认 SceneModel），一旦依赖存储层，
     * 单测就得连带起整个图存储。用 {@code Consumer<Collection<String>>} 保持解耦，
     * 生产环境由装配处传入「按 label 清图」的实现。
     *
     * <p>为 null 表示不清理（单测与只读场景），此时切换仍按原逻辑校验，
     * 但会在结果里标注 {@code purged=false}，让调用方知道「库没动过」。
     */
    private java.util.function.Consumer<java.util.Collection<String>> purgeHook;

    private volatile SceneModel active;
    private volatile SceneModel previous;

    /**
     * 单参构造：租户从 {@link TenantContext} 取，不再由调用方写死。
     *
     * <p>为什么去掉写死的 "default"：装配处硬编码租户，等于把"当前是哪个租户"
     * 固定成编译期常量，多租户部署下切租户要改代码重发版。租户来源只应该有一处
     * （上下文），注册表跟着它走。
     *
     * <p>{@link TenantContext#currentOrDefault()} 而不是 {@code get()}：启动期没有请求头，
     * 此时还没设租户，按 default 建注册表是正确语义；运行期热切换的租户归属
     * 由调用方在上下文里声明，不在这里猜。
     */
    public SceneRegistry(SceneConfigLoader loader) {
        this(TenantContext.currentOrDefault(), loader);
    }

    /** 装配清图钩子。生产环境在 GraphConfig 里接上「按 label 清图」。 */
    public void setPurgeHook(java.util.function.Consumer<java.util.Collection<String>> hook) {
        this.purgeHook = hook;
    }

    public SceneRegistry(String tenantId, SceneConfigLoader loader) {
        this.tenantId = tenantId;
        this.loader = loader;
    }

    public String tenantId() {
        return tenantId;
    }

    public SceneModel active() {
        SceneModel current = active;
        if (current == null) {
            throw new SceneConfigException("场景尚未初始化，租户 " + tenantId);
        }
        return current;
    }

    public Optional<SceneModel> previous() {
        return Optional.ofNullable(previous);
    }

    public SceneConfigLoader loader() {
        return loader;
    }

    /** 启动时初始化。campus 是默认场景，找不到就是部署错误，不做静默降级。 */
    public synchronized SceneModel initialize(String sceneId) {
        SceneModel model = loader.load(tenantId, sceneId);
        this.active = model;
        this.previous = null;
        record("initialize", null, model, "启动初始化");
        return model;
    }

    /**
     * 只校验不生效：回答"这份配置现在能不能切"。
     *
     * <p>与 {@link #switchScene} 的分工：运维要在不改变线上状态的前提下先看一眼结果，
     * 直接调切换接口等于拿线上做实验。两者走同一个加载器与同一组校验，
     * 不存在"验的时候过、切的时候不过"的可能。
     */
    public SceneValidationReport verify(String sceneId) {
        try {
            SceneModel model = loader.load(tenantId, sceneId);
            return SceneValidationReport.passed(model);
        } catch (SceneConfigException e) {
            // 解析期失败（JSON 语法错、文件读不了）没有分条的问题清单，只有一条消息。
            // 直接把消息当成唯一一条 issue：调用方拿到的报告里"失败但零问题"是不可用的。
            return SceneValidationReport.failed(tenantId, sceneId,
                    e.issues().isEmpty() ? List.of(e.getMessage()) : e.issues());
        }
    }

    /**
     * 热切换到另一个场景或另一个版本。
     *
     * <p><b>幂等：同内容不重复生效</b>。判定依据是配置字节指纹，不是 sceneId+version——
     * 版本号是人工维护的字段，忘了改时"换了内容"会被当成同一份；
     * 反过来，同一次切换被重试两次（运维手抖、脚本重跑、接口超时重发）时，
     * 若每次都记一条审计并把当前版本压进 previous，就会留下一串没有意义的切换记录，
     * 而且 previous 里躺着与 active 完全相同的版本，回滚后看起来"没变化"。
     * 两个症状排查起来都很费劲，所以这里按指纹判等：内容相同直接返回当前实例。
     *
     * <p>指纹未知（模型由测试直接构建，没有读文件）时按"不同"处理：宁可多切一次，
     * 也不能把真正的变更当成重复请求吞掉。
     */
    public SwitchOutcome switchScene(String sceneId, String operator, String reason) {
        synchronized (this) {
            SceneModel current = active();
            SceneModel next = loader.load(tenantId, sceneId);
            if (sameContent(current, next)) {
                log.info("租户 {} 场景切换 {}@{} 内容未变，按幂等跳过（指纹 {}）",
                        tenantId, next.sceneId(), next.version(), shortDigest(next));
                return new SwitchOutcome("noop", current, true, List.of());
            }
            /* 跨场景切换不再清图：三场景图数据共存。
             *
             * 之前的实现是「换业务域就清空旧场景节点」，代价是每次切场景都要重新灌图，
             * 且企业/医院账号登录时图是空的（全局场景停在别的场景，图里没有自己的节点）。
             *
             * 现在不清的理由：
             *   1) 三个场景的 graphLabel 零重叠（campus 7 类、enterprise 5 类、
             *      hospital 5 类，两两交集为空——配置层面天然分片）；
             *   2) 数据隔离由「请求者所属场景」驱动：查询按场景的标签集合过滤，
             *      榜单按场景的 idPrefix 查节点，账号 A 永远读不到场景 B 的数据；
             *   3) 全部场景的图可以同时在线，管理员切换只是换视角，不动数据。
             *
             * 同场景换版本仍走严格校验：类型变了但没清图，必须拦。
             * 保留 purgeHook 装配点：需要彻底重置某个场景时（demo-reset 的
             * force 参数）仍可显式调用，日常切换不再触发。 */
            List<String> purgedLabels = new ArrayList<>();
            boolean crossScene = !current.sceneId().equals(next.sceneId());
            if (crossScene) {
                log.info("租户 {} 跨场景切换 {} -> {}，图数据共存不清图（三场景标签零重叠，隔离由查询侧场景过滤保证）",
                        tenantId, current.sceneId(), next.sceneId());
            } else {
                // 同场景：类型/前缀变更仍需走离线迁移，不清图
                verifyHotSwitchable(current, next);
                verifyBidirectionalCompatibility(current, next);
            }
            this.previous = current;
            this.active = next;
            record("switch", current, next, reason);
            log.info("租户 {} 场景切换 {}@{} -> {}@{}，操作人 {}，跨场景={}",
                    tenantId, current.sceneId(), current.version(), next.sceneId(), next.version(), operator, crossScene);
            return new SwitchOutcome("switch", next, false, purgedLabels);
        }
    }

    /** {@link #switchScene} 的简化入口：只关心切换后的生效模型。 */
    public synchronized SceneModel switchTo(String sceneId, String operator, String reason) {
        return switchScene(sceneId, operator, reason).model();
    }

    /** 回滚到上一个版本。没有上一个版本时明确失败，不假装成功。 */
    public synchronized SceneModel rollback(String operator, String reason) {
        return rollbackOutcome(operator, reason).model();
    }

    /**
     * 回滚到上一个版本，并如实返回被清掉的图标签。
     *
     * <p><b>为什么回滚也要清图</b>：跨场景切换会清掉「旧 ∪ 新」的标签，这条路径必须对称。
     * 回滚回到旧场景时，刚生效过的那个场景（现在是 previous）的标签在当前模型里没有定义，
     * 不清就是一批没人认识的孤儿节点——它们会继续出现在全图统计与跨场景查询里，
     * 而当前场景既没有类型定义也没有页面能解释它们。切场景清、回滚不清，
     * 等于把「切换的成本」单向转嫁给了回滚操作。
     *
     * <p>同场景换版本的回滚不清图：标签集合没变，清了就是把当前场景的数据一起删掉。
     * 这与 {@link #switchScene} 的判定口径一致。
     */
    public synchronized SwitchOutcome rollbackOutcome(String operator, String reason) {
        SceneModel prev = previous;
        if (prev == null) {
            throw new SceneConfigException("没有可回滚的上一个版本");
        }
        SceneModel current = active();
        List<String> purgedLabels = new ArrayList<>();
        boolean crossScene = !current.sceneId().equals(prev.sceneId());
        if (crossScene) {
            java.util.Set<String> labels = new java.util.LinkedHashSet<>();
            current.entities().forEach(e2 -> labels.add(e2.graphLabel()));
            prev.entities().forEach(e2 -> labels.add(e2.graphLabel()));
            purgedLabels.addAll(labels);
            if (purgeHook != null) {
                purgeHook.accept(labels);
                log.info("租户 {} 跨场景回滚，已清空 {} 个标签：{}", tenantId, labels.size(), labels);
            } else {
                log.warn("租户 {} 跨场景回滚但未装配清图钩子，图库可能残留孤儿节点", tenantId);
            }
        }
        this.active = prev;
        this.previous = current;
        record("rollback", current, prev, reason);
        log.info("租户 {} 场景回滚 {}@{} -> {}@{}，操作人 {}，跨场景={}",
                tenantId, current.sceneId(), current.version(), prev.sceneId(), prev.version(), operator, crossScene);
        return new SwitchOutcome("rollback", prev, false, purgedLabels);
    }

    /** 切换审计。多租户下追责靠它，不靠日志文件。幂等跳过不入审计。 */
    public synchronized List<SwitchRecord> auditTrail() {
        return List.copyOf(audit);
    }

    /**
     * 两份配置内容是否相同。指纹任一为空视为未知，返回 false。
     *
     * <p>只比指纹不比 sceneId：跨场景时指纹必然不同，同场景换版本时指纹也会变，
     * 两种情况都该走真实切换。
     */
    private static boolean sameContent(SceneModel current, SceneModel next) {
        String a = current.configDigest();
        String b = next.configDigest();
        return a != null && b != null && a.equals(b);
    }

    private static String shortDigest(SceneModel model) {
        String d = model.configDigest();
        return d == null || d.length() <= 12 ? String.valueOf(d) : d.substring(0, 12);
    }

    /**
     * 不可热切换的字段：实体 key / graphLabel / idPrefix、关系 key。
     * 这些值已经在图库里形成标签与 id 前缀，线上直接换等于把存量数据变成孤儿。
     */
    private void verifyHotSwitchable(SceneModel current, SceneModel next) {
        Map<String, String> currentEntities = new TreeMap<>();
        for (EntityTypeDef e : current.entities()) {
            currentEntities.put(e.key(), e.graphLabel() + "|" + e.idPrefix());
        }
        Map<String, String> nextEntities = new TreeMap<>();
        for (EntityTypeDef e : next.entities()) {
            nextEntities.put(e.key(), e.graphLabel() + "|" + e.idPrefix());
        }
        List<String> issues = new ArrayList<>();
        currentEntities.forEach((key, sig) -> {
            String other = nextEntities.get(key);
            if (other == null) {
                issues.add("实体 " + key + " 在目标配置中缺失，存量图节点将失去类型定义");
            } else if (!other.equals(sig)) {
                issues.add("实体 " + key + " 的 graphLabel/idPrefix 从 " + sig + " 改为 " + other);
            }
        });
        if (!current.sceneId().equals(next.sceneId())) {
            for (String key : nextEntities.keySet()) {
                if (!currentEntities.containsKey(key)) {
                    issues.add("目标场景新增实体 " + key + "，与当前场景不同库，不能原地切换");
                }
            }
        }
        Map<String, String> currentRelations = new TreeMap<>();
        for (RelationTypeDef r : current.relations()) {
            currentRelations.put(r.key(), r.key());
        }
        for (RelationTypeDef r : next.relations()) {
            if (!currentRelations.containsKey(r.key()) && current.sceneId().equals(next.sceneId())) {
                issues.add("关系 " + r.key() + " 为新增，需确认图库已建立对应约束后再切换");
            }
        }
        if (!issues.isEmpty()) {
            throw new SceneConfigException("配置含不可热切换变更，请走新增类型/离线迁移流程", issues);
        }
    }

    /**
     * 双向兼容校验：不只判断「旧配置能不能切到新配置」，还判断「新配置能不能安全退回旧配置」。
     *
     * <p>单向校验会放过一种危险变更：新配置删掉了旧配置的事件/关系 key，切过去后
     * 想回滚时旧配置引用的 key 在新库里已经没有约束与数据，回滚看起来成功、实际留下空壳。
     * 这里用同一组判据反着再跑一遍，两边都通过才允许热切换。
     * 借鉴 Cascade 版本兼容矩阵与 Nacho / Skyve 的声明式配置注册。
     */
    private void verifyBidirectionalCompatibility(SceneModel current, SceneModel next) {
        verifyHotSwitchable(current, next);
        try {
            verifyHotSwitchable(next, current);
        } catch (SceneConfigException reverse) {
            throw new SceneConfigException("新配置无法安全退回当前版本，拒绝热切换",
                    List.of("反向校验：" + reverse.getMessage()));
        }
        String a = current.configDigest();
        String b = next.configDigest();
        if (a == null || b == null) {
            throw new SceneConfigException("配置指纹缺失，无法建立 configDigest 链",
                    List.of("current=" + a + " next=" + b));
        }
        log.info("租户 {} 双向兼容通过，configDigest 链 {} -> {}", tenantId, shortDigest(current), shortDigest(next));
    }

    private void record(String action, SceneModel from, SceneModel to, String reason) {
        audit.add(new SwitchRecord(Instant.now().toString(), action,
                from == null ? null : from.sceneId(),
                from == null ? null : from.version(),
                to.sceneId(), to.version(), reason));
        if (audit.size() > 200) {
            audit.remove(0);
        }
    }

    /**
     * 一次切换的结果。
     *
     * @param action     switch=真的换了引用；noop=内容相同按幂等跳过
     * @param model      切换后生效的模型（noop 时就是当前那份）
     * @param idempotent 是否按幂等跳过
     * @param issues     被拒绝时的原因清单；成功时为空
     */
    public record SwitchOutcome(String action, SceneModel model, boolean idempotent, List<String> issues) {
    }

    /** 一次切换的审计记录。fromVersion 为空表示初始化。 */
    public record SwitchRecord(String at, String action, String fromSceneId, String fromVersion,
                               String toSceneId, String toVersion, String reason) {
    }
}

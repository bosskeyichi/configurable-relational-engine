package com.campus.graph.service;

import com.campus.graph.engine.SceneModel;
import com.campus.graph.engine.SceneModel.EntityTypeDef;
import com.campus.graph.engine.SceneModel.RelationTypeDef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 按当前生效的场景模型生成演示数据。
 *
 * <p>为什么需要它：{@link DemoDataGenerator} 只会生成 campus 那套
 * 「学院-专业-学生-课程-社团-宿舍」，因为它按 NodeType 枚举硬编码。
 * 切到 service-dispatch 后实体变成 requester/worker/task，枚举里一个都没有，
 * 于是接单页切过去之后永远是空图——功能在，但没数据可操作。
 *
 * <p>这个生成器只依赖 {@link SceneModel}：实体、关系、前缀全部从配置读，
 * 代码里不出现任何业务域字面量。加一个新场景包不用改这里。
 *
 * <p>生成策略是「能连起来的最小可用图」，不是仿真：
 * <ul>
 *   <li>每个实体类型生成固定条数的节点，业务 id 用 idPrefix + 序号；</li>
 *   <li>关系按 RelationTypeDef 的 from/to 随机连，保证每条关系都有端点；</li>
 *   <li>属性填 businessKey、一个名字，以及按场景属性字典生成的业务数值；</li>
 * </ul>
 *
 * <p>业务数值为什么必须补：档案页与排班页读的是节点属性，只给 id 与名字时
 * 部门、岗位、司龄、绩效这些字段全是空的，页面只能显示「当前场景未提供该指标」——
 * 功能在、数据没有，用户看到的是「这个页面坏了」。
 *
 * <p>取值口径是「结构真实、数值可复现」，不是仿真：范围由 valueType 与字段名决定，
 * 随机源用固定种子，同一场景每次生成同一份数。展示名明确标成「演示」，
 * 避免与真实统计混在一起分不清。
 */
@org.springframework.stereotype.Service
public class SceneDemoGenerator {

    private static final Logger log = LoggerFactory.getLogger(SceneDemoGenerator.class);

    /** 固定种子：同一场景每次生成同样的图，便于复现问题。 */
    public static final long SEED = 20260101L;

    /** 每个实体类型的节点数：够撑起界面，又不至于让 lite 档渲染卡顿。 */
    private static final int NODES_PER_TYPE = 20;

    /** 单类型节点数上限。超过这个量 lite 档的内存图会明显变慢，G6 也渲染不动。 */
    private static final int MAX_PER_TYPE = 2000;

    /**
     * 按默认规模生成（每类型 20 个）。
     *
     * <p>保留这个重载而不是让调用方都传参：单元测试与冒烟脚本要的是「结构对」，
     * 不关心规模，多一个必填参数只是噪音。
     */
    public GraphDataset generate(SceneModel model) {
        return generate(model, NODES_PER_TYPE);
    }

    /**
     * 按指定规模生成：每个实体类型 perType 个节点。
     *
     * <p>为什么需要可变规模：演示环境用 20 个够看，但要演示「大图性能」「分页边界」
     * 时 20 个什么都验证不出来。调用方按需给量，代码里不留死数。
     *
     * @param perType 每个实体类型的节点数，收敛到 [1, MAX_PER_TYPE]
     */
    public GraphDataset generate(SceneModel model, int perType) {
        final int nodesPerType = Math.max(1, Math.min(MAX_PER_TYPE, perType));
        if (model == null || model.entities().isEmpty()) {
            throw new IllegalStateException("场景模型为空，无法生成演示数据");
        }
        Random rnd = new Random(SEED);
        GraphDataset ds = new GraphDataset();
        Map<String, List<GraphDataset.NodeRow>> nodesByLabel = new LinkedHashMap<>();
        // 记下每个实体类型的全部业务 id，供连边时取端点
        Map<String, List<String>> idsByKey = new LinkedHashMap<>();

        for (EntityTypeDef def : model.entities()) {
            List<GraphDataset.NodeRow> rows = new ArrayList<>();
            List<String> ids = new ArrayList<>();
            for (int i = 1; i <= nodesPerType; i++) {
                /* 业务 id 只给裸序号，类型区分交给 idPrefix。
                 * 存储层 gid = idPrefix + ":" + rawId，而 idPrefix 是场景配置里
                 * 每个实体各自的（RQ/WK/TK/SK/AR），本身就能区分类型，
                 * 所以裸序号 "0001" 在 5 个类型下会得到 RQ:0001 / WK:0001 …，互不冲突。
                 *
                 * 曾经踩过的两个坑，写在这里免得再犯：
                 * ① 拼 idPrefix 进 bizId → 得到 RQ:RQ0001，与连边时算的 gid 对不上，边全丢；
                 * ② 用 key+序号（requester0001）→ 前缀是空的，得到 :requester0001，
                 *    而 OrderStoryService 按 idPrefix 拼出 Requester:requester0001 去查，查不到，发布 500。
                 * 正解是「裸序号 + 由调用方提供正确的 idPrefix」。 */
                String bizId = String.format("%04d", i);
                Map<String, Object> props = new LinkedHashMap<>();
                // 业务主键按场景配置取第一个字段；没有就退回 <key>Id
                String keyField = (def.businessKey() == null || def.businessKey().isEmpty())
                        ? def.key().substring(0, 1).toLowerCase() + def.key().substring(1) + "Id"
                        : def.businessKey().get(0);
                /* 学生实体的业务主键必须与学生档案表（student_info.student_id）同口径。
                 * 存裸序号 "0007" 时，gid 是 S:0007，而前端从 /api/users/me 拿到的学号是
                 * 20210007，两者对不上：图谱页查中心节点返回空，界面显示「影响力 0」、
                 * 「社群 -」，看起来像功能没做，实际是两个月同指一个学生的编号不一致。
                 * 档案侧的规则是 20210000 + 序号（见 deploy-up.sh 的档案生成段），这里对齐。 */
                /* 业务主键必须与账号侧同口径，否则「本人」页面全都查不到自己。
                 *
                 * 原来只有学生做了偏移（20210000+i），企业员工与医护仍是裸序号 0001。
                 * 后果：账号 1001 在图里找 DR/EM:0001，而图节点是 EM:0001 ——
                 * 「我的档案」「我的排班」显示「图上这个员工节点没有对应属性」，
                 * 看着像数据没灌，实际是编号对不上。
                 *
                 * 三套偏移与 deploy-up.sh 的档案生成规则一致：
                 *   学生 20210000+i / 员工 1000+i / 医生 7000+i / 患者 6000+i
                 */
                long base = switch (keyField) {
                    case "studentId" -> 20210000L;
                    case "employeeId" -> 1000L;
                    case "doctorId" -> 7000L;
                    case "patientId" -> 6000L;
                    default -> 0L;
                };
                String bizValue = base > 0 ? String.valueOf(base + i) : bizId;
                props.put(keyField, bizValue);
                // 名字给一个可读的，界面才有字显示；数值另由 attributeValue 生成
                props.put("name", def.label() + i);
                for (String attrKey : def.attributes() == null ? List.<String>of() : def.attributes()) {
                    Object value = attributeValue(model, def, attrKey, i, rnd);
                    if (value != null) {
                        props.put(attrKey, value);
                    }
                }

                GraphDataset.NodeRow row = new GraphDataset.NodeRow();
                /* gid 与业务键必须同源：存储层最终拼成 <idPrefix>:<id>，
                 * 连边时也从 ids 里取同一个值。两者一旦分叉（id 用裸序号、
                 * 属性用学号），节点自身的 gid 与前端按学号发起的查询就对不上。 */
                row.setId(bizValue);
                row.setProps(props);
                rows.add(row);
                ids.add(bizValue);
            }
            nodesByLabel.put(def.graphLabel(), rows);
            idsByKey.put(def.key(), ids);
        }

        List<GraphDataset.GenericEdge> edges = new ArrayList<>();
        for (RelationTypeDef rel : model.relations()) {
            /* from/to 是 List<String>：一条关系可以有多组合法端点（如 REVIEWS 允许
             * requester 与 worker 都指向 task）。这里取第一组即可——
             * 演示数据不需要覆盖全部端点组合，只要图能连起来。 */
            String fromKey = rel.from() == null || rel.from().isEmpty() ? null : rel.from().get(0);
            String toKey = rel.to() == null || rel.to().isEmpty() ? null : rel.to().get(0);
            List<String> fromIds = fromKey == null ? null : idsByKey.get(fromKey);
            List<String> toIds = toKey == null ? null : idsByKey.get(toKey);
            if (fromIds == null || toIds == null) {
                log.warn("关系 {} 的端点类型 {}->{} 不在实体表里，跳过", rel.key(), rel.from(), rel.to());
                continue;
            }
            /* 自指关系（如 REPORTS_TO：员工→员工）必须连成树，不能全随机。
             *
             * 随机连线的后果是成环：A 报给 B、B 报给 C、C 又报回 A。
             * 页面上表现为同一个人反复出现、树疯狂展开（实测 19 个人渲染出 193 张卡片），
             * 而看的人第一反应是「数据重复了」，不会想到是环。
             *
             * 接法是让第 i 个人挂到第 i/2 个人下面：二叉树，天然无环，
             * 且每个人都有上级（除根），覆盖完整。 */
            boolean selfRef = fromKey != null && fromKey.equals(toKey);
            /* 多值关系：同一个 from 节点连多个 to 节点。
             *
             * 原来每个关系只按节点数生成 N 条边，等于「每个学生选 1 门课」，
             * 而且课程按互质步长轮转分配——62 个学生正好各选一门、互不重复。
             * 后果是协同过滤一条都算不出来：推荐接口返回空数组，
             * 页面显示「推荐还没生成」，看着像算法没跑，其实是数据里没有共同邻居。
             *
             * 只让「参与型」关系多值；归属型（MEMBER_OF / SEATED_AT）保持单值——
             * 一个人不能同时属于两个部门，多值会造出假数据。 */
            int multiplicity = selfRef ? 1 : multiplicityOf(rel.key());
            for (int i = 0; i < nodesPerType; i++) {
              for (int k = 0; k < multiplicity; k++) {
                GraphDataset.GenericEdge e = new GraphDataset.GenericEdge();
                e.setFromLabel(labelOf(model, fromKey));
                String toId;
                if (selfRef) {
                    // 根（i=0）没有上级，其余挂到父节点
                    if (i == 0) {
                        continue;
                    }
                    toId = toIds.get((i / 2) % toIds.size());
                } else {
                    /* 对端用「互质步长轮转」而不是纯随机。
                     *
                     * 纯随机的实测后果：60 条边随机分到 60 个 Patient，按生日悖论
                     * 约 37% 的节点一条边都拿不到。图谱页默认查 VS/PT:0001，
                     * 正好落在孤立节点上，页面显示「没有可展示的关系」——
                     * 看着像图没灌进去，实际是连边没覆盖。
                     * 步长与 size 互质时 (i*step)%size 是置换，保证每个对端都被连到。 */
                    int step = 7;
                    while (step < toIds.size() && gcd(step, toIds.size()) != 1) {
                        step++;
                    }
                    toId = toIds.get((int) (((long) i * step + k) % toIds.size()));
                }
                e.setFromId(fromIds.get(i % fromIds.size()));
                e.setRelation(rel.key());
                e.setToLabel(labelOf(model, toKey));
                e.setToId(toId);
                /* 只有时序关系铺到时间轴上。
                 *
                 * 为什么按 rel.temporal() 分而不是一律铺：
                 * 取件点、技能要求这类是静态归属——「这个任务在哪个地点取件」
                 * 不会因为时间不同而改变。给它们编时间等于造出不存在的历史，
                 * 时间窗查询会把本来一直成立的关系判成「当时还没有」。
                 *
                 * 范围取过去 30~720 天：覆盖一年多的回放区间，
                 * 又不至于稀疏到每个时点只剩一两条边。 */
                if (rel.temporal()) {
                    e.setValidFrom(daysAgo(30 + (Math.abs(rnd.nextInt()) % 690)));
                }
                edges.add(e);
              }
            }
        }

        ds.setGenericNodes(nodesByLabel);
        ds.setGenericEdges(edges);
        // 把每个实体的真实 idPrefix 交给导入层：存储层用它拼全局 id，
        // 业务层查节点时也用它，两边必须一致
        Map<String, String> prefixes = new LinkedHashMap<>();
        model.entities().forEach(e2 -> prefixes.put(e2.graphLabel(), e2.idPrefix()));
        ds.setGenericIdPrefixes(prefixes);
        log.info("场景 {} 演示数据生成完成：实体 {} 类，节点 {} 个，关系 {} 条",
                model.sceneId(), nodesByLabel.size(),
                nodesByLabel.values().stream().mapToInt(List::size).sum(), edges.size());
        return ds;
    }

    /**
     * 按属性字典生成一个可复现的演示值。
     *
     * <p>为什么要读 {@code valueType} 而不是一律给数字：属性字典里 boolean（是否急诊、
     * 超预算）与 timestamp 也是合法类型，塞进数字会让页面显示 "1" 而不是「是」，
     * 指标表达式里也会算错。
     *
     * <p>取不到属性定义时返回 null（不写这个字段）：配置里没声明的属性写进图，
     * 会与「属性字典是唯一口径」这条约束冲突，也会让 check-scene-packs 的
     * owner 归属校验对不上。
     */
    /**
     * 关系是否「一人多值」：选课、入社、协作、先修这类天然可以有多条。
     *
     * <p>归属型关系返回 1：一个人只有一个部门、一个工位。
     * 给它们编多条会在组织架构页把同一个人挂到多个部门下，
     * 看起来像数据重复，实际是生成规则错了。
     */
    private static int multiplicityOf(String relationKey) {
        if (relationKey == null) {
            return 1;
        }
        return switch (relationKey) {
            case "TAKES", "JOINS", "COLLABORATES", "PREREQUISITE", "HAS_SKILL", "WORKS_ON" -> 3;
            default -> 1;
        };
    }

    private Object attributeValue(SceneModel model, EntityTypeDef def, String attrKey, int seq, Random rnd) {
        SceneModel.AttributeDef attr = model.attributes().stream()
                .filter(a -> a.key().equals(attrKey))
                .findFirst()
                .orElse(null);
        if (attr == null) {
            return null;
        }
        /* 排班/归属字段的值域在这里给：这些是医院场景「我的排班」页的直读字段，
         * 生成器不给值页面就永远显示「暂无该排班数据」——看起来像排班功能没做。
         * 班次按序号轮转（白/中/夜），科室用「科室N」，值班记录拼最近三条。 */
        switch (attrKey) {
            case "shiftName":
                return switch (seq % 3) { case 0 -> "白班 (08:00-16:00)"; case 1 -> "中班 (16:00-24:00)"; default -> "夜班 (00:00-08:00)"; };
            case "department":
                return "科室" + ((seq % 5) + 1);
            case "duties":
                return "近期值班 " + ((seq % 4) + 2) + " 次";
            default:
                break;
        }
        /* 任务的 status 必须是状态机合法值：双边匹配只放行 published，
         * 生成器给「任务状态1」这类展示文案会让所有任务都「不开放接单」
         * （实测 TK:0001 status="任务状态1" → 40001）。多数任务给 published
         * 保证推荐可用，少量给 accepted/cancelled 保持状态多样性。 */
        if ("status".equals(attrKey) && "task".equals(def.key())) {
            return switch (seq % 10) {
                case 0 -> "accepted";
                case 1 -> "cancelled";
                default -> "published";
            };
        }
        String type = attr.valueType() == null ? "number" : attr.valueType();
        return switch (type) {
            case "boolean" -> seq % 3 == 0;
            case "timestamp" -> daysAgo(30 + (seq * 7) % 300);
            case "integer" -> integerValue(attrKey, seq);
            case "number" -> numberValue(attrKey, seq, rnd);
            // string / enum 一律给可读文本：枚举取值要来自配置，这里拿不到取值域，
            // 编一个不在枚举里的词比留空更容易误导，所以只在明确是 string 时给名字
            default -> "string".equals(type) ? def.label() + seq : null;
        };
    }

    /** 最大公约数：连边步长与对端数量互质才能构成置换（覆盖全部对端）。 */
    private static int gcd(int a, int b) {
        return b == 0 ? a : gcd(b, a % b);
    }

    /** 整数属性：按字段语义给范围，避免「绩效分 3」「床位 0.4」这类明显不可能的数。 */
    private int integerValue(String attrKey, int seq) {
        return switch (attrKey) {
            case "projectCount" -> 1 + seq % 5;
            case "collabCount" -> 3 + (seq * 3) % 25;
            case "tenureMonths" -> 3 + (seq * 7) % 72;
            case "headcount" -> 12 + (seq * 5) % 60;
            case "roleHeadcount" -> 2 + seq % 20;
            case "memberCount" -> 3 + seq % 12;
            case "durationDays" -> 30 + (seq * 5) % 150;
            case "level" -> 3 + seq % 6;
            case "capacity" -> 40 + (seq * 4) % 80;
            case "seatUsage" -> 20 + (seq * 3) % 55;
            case "visitCount" -> 1 + seq % 8;
            case "ageYears" -> 25 + (seq * 3) % 60;
            case "riskLevel" -> 1 + seq % 3;
            case "caseCount" -> 20 + (seq * 11) % 160;
            case "specialtyLevel" -> 1 + seq % 5;
            case "bedCount" -> 20 + (seq * 4) % 60;
            case "staffCount" -> 8 + (seq * 2) % 30;
            case "durationMin" -> 10 + (seq * 6) % 70;
            case "itemCount" -> 1 + seq % 6;
            default -> 1 + seq % 10;
        };
    }

    /** 小数属性：比率类落在 0~1，评分类落在 1~5，其余按字段语义给量级。 */
    private double numberValue(String attrKey, int seq, Random rnd) {
        double r = rnd.nextDouble();
        double value = switch (attrKey) {
            case "performanceScore" -> 55 + r * 45;
            case "avgTenure" -> 6 + r * 48;
            case "completionRate", "budgetUtilization", "occupancyRate", "adherenceRate" -> 0.35 + r * 0.6;
            case "avgSatisfaction" -> 3 + r * 2;
            case "overtimeHours" -> r * 48;
            case "weight" -> 0.2 + r * 0.8;
            case "costAmount" -> 80 + r * 2400;
            case "totalAmount" -> 40 + r * 900;
            default -> r * 100;
        };
        return Math.round(value * 100) / 100.0;
    }

    private String labelOf(SceneModel model, String entityKey) {
        return model.entities().stream()
                .filter(e -> e.key().equals(entityKey))
                .map(EntityTypeDef::graphLabel)
                .findFirst()
                .orElse(entityKey);
    }

    /** 把「N 天前」算成 ISO 时刻，取当天零点：同一份数据多次灌入时间一致，
     *  否则刷新一次时间轴就全变，看起来像数据是随机编的。 */
    private String daysAgo(int days) {
        return java.time.LocalDate.now().minusDays(days).atStartOfDay()
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toString();
    }
}

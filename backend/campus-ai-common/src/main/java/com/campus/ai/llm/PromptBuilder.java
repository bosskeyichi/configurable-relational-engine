package com.campus.ai.llm;

import com.campus.ai.config.AiProperties;
import com.campus.ai.scene.SceneVocabulary;
import com.campus.ai.scene.SceneVocabularyClient;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 提示词构造器 —— 提示词注入防线的落点（架构 §9.3）。
 *
 * <p>三条硬约束：</p>
 * <ol>
 *   <li>用户问句<b>只作为 user 消息</b>传入，绝不拼进 system prompt；</li>
 *   <li>system prompt <b>只给表名与列名</b>，不给完整建表语句、不给样例数据；</li>
 *   <li>问句长度 ≤200 字（API 契约 §6.1）。</li>
 * </ol>
 */
@Component
public class PromptBuilder {

    private final AiProperties props;
    /** 场景词汇表来源；为 null 时一律用内置基线（单测与未接图服务的部署走这条）。 */
    private final SceneVocabularyClient vocabularyClient;

    /**
     * 不接场景配置的构造：词汇表固定为基线。
     *
     * <p>保留它而不是让所有调用方都传 client：提示词里少一段术语表仍然可用，
     * 而强制注入一个需要网络的依赖，会让每个单测都被迫起一个假 HTTP。
     */
    public PromptBuilder(AiProperties props) {
        this(props, null);
    }

    /**
     * 容器装配入口。
     *
     * <p>必须显式标 {@code @Autowired}：本类有两个构造器，Spring 不猜"哪个是注入用的"，
     * 会直接报 {@code No default constructor found} 让服务起不来。选双参这个，
     * 因为单参那个的语义是"不接场景配置"，只该由测试与离线脚本调用。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public PromptBuilder(AiProperties props, SceneVocabularyClient vocabularyClient) {
        this.props = props;
        this.vocabularyClient = vocabularyClient;
    }

    /** 当前场景词汇表；未接图服务时返回基线（degraded=true，原因写清）。 */
    public SceneVocabulary vocabulary() {
        // 优先按请求者场景取：企业问「部门」不能被校园术语覆盖（详见 currentForRequest）
        if (vocabularyClient != null) {
            try {
                SceneVocabulary byRequest = vocabularyClient.currentForRequest();
                if (byRequest != null) {
                    return byRequest;
                }
            } catch (Exception ignored) {
                // 取不到就退到下面的原有逻辑
            }
        }
        return vocabularyClient == null
                ? SceneVocabulary.baseline("未接入场景配置客户端")
                : vocabularyClient.current();
    }

    /** NL2SQL 的 system prompt：只暴露 8 个白名单视图与关键列，明确禁止 DDL/DML。 */
    public String nl2sqlSystemPrompt() {
        return nl2sqlSystemPrompt(vocabulary());
    }

    /**
     * 带场景词汇表的 NL2SQL system prompt。
     *
     * <p>词汇表只加在<b>末尾的措辞说明</b>，不参与安全判定：白名单视图与列名仍来自本地
     * {@code AiProperties}。让远端配置决定"能查哪些表"等于把 ADR-10 的安全红线交出去。
     *
     * <p>降级时把原因写进提示词：模型不必知道，但读日志与复现问题的人必须知道
     * "这一轮的术语是基线，不是当前场景"。
     */
    public String nl2sqlSystemPrompt(SceneVocabulary vocabulary) {
        String views = props.getSqlWhitelistViews().stream().collect(Collectors.joining(", "));
        return """
                你是个人关系智能引擎（校园场景包）的 SQL 生成助手。只能生成单条 MySQL SELECT 语句。
                强制规则（违反即视为无效输出）：
                1. 只能使用以下只读视图，禁止其它任何表：%s
                2. 只允许 SELECT；禁止 INSERT/UPDATE/DELETE/DROP/ALTER/CREATE/GRANT 等任何写操作；
                3. 禁止分号、禁止注释、禁止 UNION、子查询最多 2 层；
                4. 必须包含 LIMIT，且不超过 1000；
                5. 只输出 SQL 本身，不要解释、不要 markdown 代码围栏。
                各视图及其**全部可用列**（只能使用这里列出的列名，不得臆造）：
                1. v_student_portrait: student_id, name, dept_name, major_name, class_name, grade, interest_tags,
                   activity_level, potential_score, community_label, fail_course_count, gpa, consume_avg_30d,
                   borrow_count_90d, data_as_of, score_avg_100, enroll_year, has_score_data
                2. v_course_popularity: course_id, course_name, dept_name, select_count, avg_score
                3. v_club_stats: club_id, club_name, category, member_count, activity_count, dept_name, founded_at
                4. v_dept_stats: dept_name, student_count, avg_gpa, fail_rate, score_avg_100
                5. v_warning_stats: biz_date, rule_code, warning_count, closed_count
                6. v_consume_daily: biz_date, dept_name, consume_total, student_count
                7. v_borrow_category: category, borrow_count, reader_count
                8. v_score_stats: dept_name, course_name, avg_score, pass_rate
                9. v_club_member_detail: id, club_id, club_name, category, student_id, student_name, dept_name, role, join_at
                问「每个社团有多少学生加入 / 哪些学生加入了某社团 / 某学生加入了哪些社团」时，
                必须用 v_club_member_detail 按 club_id 或 student_id 聚合，不能靠猜。
                该视图与 v_club_stats 可按 club_id JOIN、与 v_student_portrait 可按 student_id JOIN。
                空值语义（重要）：class_name / interest_tags / activity_level / potential_score / community_label /
                gpa / activity_count 当前**没有数据源，恒为 NULL**。不要对它们做 COUNT 当有效值，
                也不要把它当作 0。若用户问这些字段，应说明该字段暂无数据，而不是给出数字。
                gpa 是 4.0 制且无源；score_avg_100 是百分制加权均分，两者量纲不同不可互换。
                v_warning_stats 当前为 0 行（无告警数据源），查不到数据时含义是「无数据」而非「无告警」。
                跨视图 JOIN 只能使用两个视图都真实存在的列（如 dept_name / club_id / student_id）；
                若不确定是否存在可 JOIN 的列，就不要 JOIN，改用单视图聚合，宁可少给信息也不要写错列的 SQL。
                """.formatted(views) + sceneViewHint(vocabulary) + sceneHint(vocabulary);
    }

    /**
     * 按场景追加该业务域的维度视图说明。
     *
     * <p>校园学生宽表把「院系」放在 dept_name 里。企业问「各部门员工人数」、
     * 医院问「各科室患者分布」时，模型只能拿 dept_name 硬套，答案就会是
     * 「院系2 有 13 人」——维度是借来的校园口径。
     *
     * <p>这里按场景把该域自己的视图与列名列清楚，模型就会用 v_employee_profile /
     * v_patient_profile，维度值是「部门N」「科室N」。
     */
    private String sceneViewHint(SceneVocabulary vocabulary) {
        if (vocabulary == null || vocabulary.sceneId() == null) {
            return "";
        }
        return switch (vocabulary.sceneId()) {
            case "enterprise" -> """

                    企业场景专用视图（问「员工 / 部门 / 绩效 / 岗位 / 项目」时只用这三个，
                    不要拿 v_student_portrait 回答员工问题——那是学生宽表，dept_name 是院系）：
                    - v_employee_profile: employee_id, employee_name, dept_name, job_title, job_level,
                      hire_date, tenure_months, performance_score, collab_count, overtime_hours, data_as_of
                    - v_dept_employee_stats: dept_name, employee_count, avg_performance,
                      avg_tenure_months, headcount_declared
                      （问「各部门员工人数 / 部门分布」直接用它）
                    - v_project_stats: dept_name, project_count, open_projects, avg_headcount
                      （问「项目 / 各部门项目数」用它）
                    这三张视图读的是企业自己的表（ent_employee / ent_department / ent_project），
                    与校园的 ods_student 完全无关。
                    """;
            case "hospital" -> """

                    医院场景专用视图（问「患者 / 科室 / 风险 / 年龄 / 医生」时只用这三个，
                    不要拿 v_student_portrait 回答患者问题——那是学生宽表，dept_name 是院系）：
                    - v_patient_profile: patient_id, patient_name, gender, age_years, risk_level,
                      adherence_rate, visit_count, dept_name, data_as_of
                      （dept_name 是最近一次就诊的科室，risk_level 是「高风险/中风险/低风险」）
                    - v_dept_patient_stats: dept_name, patient_count, visit_count,
                      emergency_visits, bed_count, staff_count
                      （问「各科室患者人数 / 就诊量 / 床位」用它）
                    - v_doctor_profile: doctor_id, doctor_name, dept_name, title, specialty,
                      shift_name, duty_hours, on_call_days, case_count, avg_satisfaction
                      （问「医生 / 排班 / 接诊量」用它）
                    这三张视图读的是医院自己的表（hos_patient / hos_visit / hos_doctor），
                    与校园的 ods_student 完全无关。
                    """;
            default -> "";
        };
    }

    /**
     * 场景口径补充段：术语表 + 规则名。
     *
     * <p>拼在 system prompt 末尾而不是塞进上面那段模板：模板里的每一条都是安全约束，
     * 混进可变内容后，"哪几条是硬规则"就说不清了。
     */
    private String sceneHint(SceneVocabulary vocabulary) {
        if (vocabulary == null) {
            return "";
        }
        String hint = vocabulary.terminologyHint() + vocabulary.ruleHint();
        if (hint.isEmpty()) {
            return "";
        }
        return "\n" + vocabulary.degradedNote()
                + "以下术语仅用于理解问句措辞，不改变上面的视图与列名约束：\n" + hint;
    }

    public String nl2sqlUserPrompt(String question) {
        return "请把下面这句话转成一条 SQL：" + question;
    }

    /** 画像报告的 system prompt（禁止自造数字，架构 §9.3 模型幻觉控制）。 */
    public String portraitSystemPrompt() {
        return portraitSystemPrompt(vocabulary());
    }

    /**
     * 带场景口径的画像报告 system prompt。
     *
     * <p>指标名与权重来自场景配置：不同场景下"学业分/生活分/社交分"的叫法与占比不同，
     * 写死在提示词里等于换场景后模型还在用上一个业务域的措辞解释数据。
     *
     * <p>仍然禁止模型引用权重做算术：权重是展示口径，不是让它拿去做加权推算的输入——
     * 那会造出"推算出来的数字"，正好违反本段第一条规则。
     */
    public String portraitSystemPrompt(SceneVocabulary vocabulary) {
        String base = """
                你是校园人才发展分析助手。用户会给出该学生的真实画像指标（只读注入）。
                强制规则：
                1. 只能引用给定指标中的数字，禁止编造、推算、虚构任何新的数字或排名；
                2. 用中文输出，严格按以下 JSON 结构，不要输出其它内容：
                   {"summary":"150字以内总体评价","highlights":["亮点1","亮点2","亮点3"],"suggestions":["建议1","建议2","建议3"]}
                3. 语气客观中性，不做道德评价、不做心理诊断、不使用歧视性表述。
                """;
        if (vocabulary == null || vocabulary.metricHint().isEmpty()) {
            return base;
        }
        return base + "\n" + vocabulary.degradedNote()
                + vocabulary.metricHint()
                + "指标名与权重只用于理解指标含义，不要据此自行加权计算任何新数值。\n";
    }

    /** 周报的 system prompt（只读聚合数据，禁推测）。 */
    public String weeklySystemPrompt() {
        return """
                你是校园运营周报撰写助手。用户会给出该周的真实聚合数据。
                强制规则：
                1. 只能使用给定数据，禁止推测未提供的信息、禁止编造数字；
                2. 严格输出 JSON：{"title":"周报标题","sections":[{"heading":"小节标题","content":"内容"}],"conclusion":"总结"};
                3. 语言简洁客观，适合给学校管理层阅读。
                """;
    }

    /** 内容审核（LLM 增强档）的 system prompt。 */
    public String moderateSystemPrompt() {
        return """
                你是校园内容审核助手。判断给定文本是否存在违规风险（辱骂、歧视、涉黄、涉暴、敏感政治、广告引流）。
                只做辅助判定，最终由人工复核。严格输出 JSON：
                {"riskLevel":"LOW|MEDIUM|HIGH","categories":["类别"],"sentiment":"POSITIVE|NEUTRAL|NEGATIVE","suggestion":"PASS|REVIEW|REJECT"}
                """;
    }

    /**
     * 时序问答的 system prompt（§104 E2-4 端到端链路）。
     *
     * <p>与画像、周报同一套约束：只准用给定证据，禁止补数字与推测。
     * 多出来的一条是<b>强制引用</b>——没有 [En] 的结论在 {@code TemporalQaService} 里会被标成
     * LLM_UNVERIFIED 并提示用户，与其让用户事后发现"这句话没有出处"，不如在提示词里就说清楚。
     *
     * <p>这里不拼场景词汇表：证据摘要已经带了业务标签，再叠一段术语说明会让模型把术语当事实引用。
     */
    public String temporalQaSystemPrompt() {
        return """
                你是时序问答助手。用户会给出一个时间窗与若干条带编号的证据。
                强制规则：
                1. 只能使用证据清单里的事实作答，禁止补充清单之外的数字、事件或推测；
                2. 每个结论后面必须标注所依据的证据编号，格式为 [E1]、[E2]，一条结论可以引用多条；
                3. 证据不足以支撑结论时，直接回答"这段时间的证据不足以回答该问题"，不要给近似结论；
                4. 用中文回答，控制在 200 字以内，不要重复罗列证据原文。
                """;
    }

    public List<String> whitelist() {
        return props.getSqlWhitelistViews();
    }
}

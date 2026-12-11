package com.campus.graph.service;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/**
 * 演示数据生成器（lite 档 / 现场演示 / 端到端冒烟用）。
 *
 * <p>为什么需要它：full 档的图数据来自 Spark 从 MySQL ODS 导出，
 * lite 档没有 Hadoop/Spark，也没有跑过数据生成任务时图是空的，
 * 前端 G6 打开就是白板——演示风险很高。这里用固定种子生成一份
 * <b>结构真实、规模可调</b>的小图，保证"打开就能演示"。
 *
 * <p>种子固定 20260101（项目负责人确认 Q-B：纯模拟数据 + 固定随机种子），
 * 因此每次生成的数据完全一致，演示可复现。
 */
@Component
public class DemoDataGenerator {

    /** 项目负责人确认 Q-B：固定随机种子 */
    public static final long SEED = 20260101L;

    private static final String[] DEPTS = {"计算机学院", "数学学院", "外国语学院", "经济管理学院", "机械工程学院"};
    private static final String[] CLUB_CATEGORIES = {"学术科技", "文化艺术", "体育竞技", "志愿公益"};
    private static final String[] CLUB_NAMES = {"算法社", "机器人队", "辩论队", "篮球社", "摄影社",
            "志愿服务队", "英语角", "程序设计协会"};

    /**
     * 生成演示图。
     *
     * @param studentCount 学生数（lite 档建议 500~2000，full 档 20000）
     */
    public GraphDataset generate(int studentCount) {
        Random random = new Random(SEED);
        GraphDataset dataset = new GraphDataset();

        // 院系与专业
        for (int d = 0; d < DEPTS.length; d++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("name", DEPTS[d]);
            dataset.getDepts().add(new GraphDataset.NodeRow(String.valueOf(d + 1), p));
        }
        for (int m = 0; m < 12; m++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("name", "专业" + (m + 1));
            p.put("deptId", String.valueOf(m % DEPTS.length + 1));
            dataset.getMajors().add(new GraphDataset.NodeRow(String.valueOf(100 + m), p));
        }

        // 教师
        for (int t = 1; t <= 60; t++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("name", "教师" + t);
            p.put("deptId", String.valueOf(t % DEPTS.length + 1));
            p.put("title", t % 3 == 0 ? "副教授" : (t % 5 == 0 ? "教授" : "讲师"));
            dataset.getTeachers().add(new GraphDataset.NodeRow(String.valueOf(9000 + t), p));
        }

        // 课程：按院系分布，含公共课
        int courseCount = Math.max(60, studentCount / 8);
        for (int c = 1; c <= courseCount; c++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("name", "课程" + c);
            p.put("credit", 2 + (c % 3));
            p.put("deptId", String.valueOf(c % DEPTS.length + 1));
            p.put("courseType", c <= 20 ? "必修" : "选修");
            dataset.getCourses().add(new GraphDataset.NodeRow(String.valueOf(1000 + c), p));
            Map<String, Object> ed = new LinkedHashMap<>();
            ed.put("to", String.valueOf(c % DEPTS.length + 1));
            dataset.getCourseInDept().add(new GraphDataset.EdgeRow(String.valueOf(1000 + c),
                    String.valueOf(c % DEPTS.length + 1), ed));
        }

        // 社团
        for (int b = 0; b < CLUB_NAMES.length; b++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("name", CLUB_NAMES[b]);
            p.put("category", CLUB_CATEGORIES[b % CLUB_CATEGORIES.length]);
            dataset.getClubs().add(new GraphDataset.NodeRow(String.valueOf(300 + b), p));
        }

        // 宿舍
        int dormCount = Math.max(20, studentCount / 4);
        for (int d = 1; d <= dormCount; d++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("building", (d % 6 + 1) + "栋");
            p.put("room", String.valueOf(101 + d % 40));
            p.put("gender", d % 2 == 0 ? "F" : "M");
            dataset.getDorms().add(new GraphDataset.NodeRow(String.valueOf(5000 + d), p));
        }

        // 学生 + 关系
        for (int s = 1; s <= studentCount; s++) {
            String sid = String.valueOf(20210000 + s);
            String deptId = String.valueOf(s % DEPTS.length + 1);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("name", "学生" + s);
            p.put("deptId", deptId);
            p.put("deptName", DEPTS[s % DEPTS.length]);
            p.put("classId", String.valueOf(2000 + (s % 20)));
            p.put("grade", "2021");
            p.put("potentialScore", 55 + random.nextInt(45));
            p.put("activityLevel", new String[]{"HIGH", "MEDIUM", "LOW"}[s % 3]);
            dataset.getStudents().add(new GraphDataset.NodeRow(sid, p));

            // 选课：每人 5-12 门，尽量落在本院系（形成社群结构）
            int takeCount = 5 + random.nextInt(8);
            for (int k = 0; k < takeCount; k++) {
                int courseNo = (s % 4 == 0)
                        ? 1 + random.nextInt(courseCount)                       // 25% 跨院系选课
                        : (s % DEPTS.length) * (courseCount / DEPTS.length) + 1 + random.nextInt(Math.max(1, courseCount / DEPTS.length));
                int cid = 1000 + Math.min(courseNo, courseCount);
                Map<String, Object> ep = new LinkedHashMap<>();
                ep.put("term", "2025-2026-1");
                ep.put("score", 55 + random.nextInt(45));
                ep.put("isFail", (55 + random.nextInt(45)) < 60 ? 1 : 0);
                dataset.getTakes().add(new GraphDataset.EdgeRow(sid, String.valueOf(cid), ep,
                        enrolledAt(random, sid)));
            }

            // 社团：约 40% 学生加入
            if (s % 5 < 2) {
                Map<String, Object> ep = new LinkedHashMap<>();
                ep.put("role", s % 7 == 0 ? "部长" : "成员");
                dataset.getJoins().add(new GraphDataset.EdgeRow(sid, String.valueOf(300 + s % CLUB_NAMES.length), ep,
                        joinedAt(random, sid)));
            }

            // 宿舍
            dataset.getLivesIn().add(new GraphDataset.EdgeRow(sid, String.valueOf(5000 + (s % dormCount) + 1), null,
                    movedInAt(random, sid)));

            // 专业归属
            Map<String, Object> mb = new LinkedHashMap<>();
            dataset.getBelongsTo().add(new GraphDataset.EdgeRow(sid,
                    String.valueOf(100 + (s % 12)), mb));
        }

        return dataset;
    }

    /* 选课、入社团、入住这三类边散布在过去 720 天内。
     *
     * 为什么要散布而不是全写成「现在」：时间窗查询只看 validFrom <= asOf 的边，
     * 全落在今天意味着拖到任何一个历史时点都只剩空图或全图，回放看起来是坏的。
     * 用学生 id 做主种子偏移，保证同一份数据每次灌出来时间一致——
     * 演示时刷新一次时间轴就全变，会让人怀疑数据是编的。 */
    private String enrolledAt(java.util.Random random, String studentId) {
        return daysAgo(120 + (Math.abs(studentId.hashCode() * 37 + random.nextInt(400)) % 600));
    }

    private String joinedAt(java.util.Random random, String studentId) {
        return daysAgo(60 + (Math.abs(studentId.hashCode() * 53 + random.nextInt(300)) % 640));
    }

    private String movedInAt(java.util.Random random, String studentId) {
        return daysAgo(30 + (Math.abs(studentId.hashCode() * 71 + random.nextInt(200)) % 690));
    }

    /** 把「N 天前」算成 ISO 时刻，取当天零点，避免同一批数据每次毫秒都不同。 */
    private String daysAgo(int days) {
        return java.time.LocalDate.now().minusDays(days).atStartOfDay()
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toString();
    }
}

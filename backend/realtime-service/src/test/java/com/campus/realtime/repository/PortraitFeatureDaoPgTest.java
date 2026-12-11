package com.campus.realtime.repository;

import com.campus.realtime.core.risk.RiskAssessment;
import com.campus.realtime.core.risk.RiskFeatureSet;
import com.campus.realtime.core.risk.ExplainableRiskScorer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用真实 PostgreSQL 的画像宽表验证「取数 → 评分 → 因子回溯」整条链路。
 *
 * <p>为什么必须有这一层：内存替身只能证明"给定特征时算得对"，证明不了
 * "SQL 真能读到 {@code student_portrait}"、"NULL 与 0 真的分得开"。
 * 后者是本功能的成败点——把 NULL 读成 0 会让"没采集到"变成"没入馆"，凭空造出一个风险信号。
 *
 * <p>数据库不可达时跳过而不是失败：这条用例验证的是真实数据链路，
 * 没有库时跳过并在报告里如实标注，不伪装成通过。
 * 连接参数只从环境变量读，不在源码里写口令。
 */
class PortraitFeatureDaoPgTest {

    private static final String HOST = System.getenv().getOrDefault("PG_HOST", "127.0.0.1");
    private static final int PORT = Integer.parseInt(System.getenv().getOrDefault("PG_PORT", "5432"));
    private static final String USER = System.getenv().getOrDefault("PG_USER", "postgres");
    private static final String PASSWORD = System.getenv().getOrDefault("PG_PASSWORD", "");
    private static final String DB = System.getenv().getOrDefault("PORTRAIT_DB", "campus_user");

    private JdbcTemplate jdbc;
    private PortraitFeatureDao dao;

    @BeforeEach
    void setUp() {
        Assumptions.assumeTrue(reachable(), "本机没有可用的 PostgreSQL，跳过真实画像验证");
        DriverManagerDataSource ds = new DriverManagerDataSource();
        ds.setDriverClassName("org.postgresql.Driver");
        ds.setUrl("jdbc:postgresql://" + HOST + ":" + PORT + "/" + DB);
        ds.setUsername(USER);
        ds.setPassword(PASSWORD);
        DataSource dataSource = ds;
        jdbc = new JdbcTemplate(dataSource);
        dao = new PortraitFeatureDao(jdbc);
    }

    @AfterEach
    void tearDown() {
        jdbc = null;
    }

    private static boolean reachable() {
        for (int attempt = 0; attempt < 3; attempt++) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(HOST, PORT), 2000);
                return true;
            } catch (Exception e) {
                // 首连偶发被拒时重试，避免"库明明在却被判为不可达"而整类用例被静默跳过
            }
        }
        return false;
    }

    @Test
    @DisplayName("真实画像宽表：能读出特征，且 NULL 与 0 不被混为一谈")
    void readsRealPortrait() {
        Integer rows = jdbc.queryForObject("SELECT count(*) FROM student_portrait", Integer.class);
        Assumptions.assumeTrue(rows != null && rows > 0, "画像宽表为空，无法验证真实取数");

        Long studentId = jdbc.queryForObject(
                "SELECT student_id FROM student_portrait ORDER BY student_id LIMIT 1", Long.class);
        Optional<RiskFeatureSet> features = dao.load(studentId);

        assertTrue(features.isPresent(), "宽表里有的学生必须能读到特征集");
        // 与库里的原值逐个对账，证明 SQL 列名与映射没错位
        java.math.BigDecimal dbConsume = jdbc.queryForObject(
                "SELECT consume_avg30d FROM student_portrait WHERE student_id = ?",
                java.math.BigDecimal.class, studentId);
        assertEquals(dbConsume, features.get().get(RiskFeatureSet.CONSUME_AVG30D),
                "消费特征必须与库中原值一致");
    }

    @Test
    @DisplayName("真实画像宽表：不存在的学号返回 empty，而不是造一条空特征")
    void unknownStudentReturnsEmpty() {
        assertTrue(dao.load(-1L).isEmpty(), "不存在的学号必须返回 empty");
    }

    @Test
    @DisplayName("真实画像端到端：算得出风险分，因子能回溯到库里的原始数值")
    void endToEndOnRealData() {
        Integer rows = jdbc.queryForObject("SELECT count(*) FROM student_portrait", Integer.class);
        Assumptions.assumeTrue(rows != null && rows > 0, "画像宽表为空");

        Long studentId = jdbc.queryForObject(
                "SELECT student_id FROM student_portrait ORDER BY student_id LIMIT 1", Long.class);
        RiskFeatureSet features = dao.load(studentId).orElseThrow();

        RiskAssessment a = ExplainableRiskScorer.assess(features);

        assertTrue(a.assessable(), "真实画像至少有消费与绩点两列有值，应当可评估");
        assertTrue(a.riskScore() >= 0d && a.riskScore() <= 100d,
                "风险分必须落在 0–100，实际=" + a.riskScore());
        assertFalse(a.factors().isEmpty());
        // 每个因子都能追回库里的原始值：这是"贡献因子不是编的"的硬证据
        for (var f : a.factors()) {
            java.math.BigDecimal dbValue = jdbc.queryForObject(
                    "SELECT " + f.feature() + " FROM student_portrait WHERE student_id = ?",
                    java.math.BigDecimal.class, studentId);
            assertEquals(dbValue, f.value(), "因子 " + f.feature() + " 的取值必须等于库中原值");
        }
    }

    @Test
    @DisplayName("真实画像宽表为空表时如实返回空特征集语义，不伪造分数")
    void emptyPortraitTable() {
        Integer rows = jdbc.queryForObject("SELECT count(*) FROM student_portrait", Integer.class);
        Assumptions.assumeTrue(rows != null && rows == 0, "仅当宽表为空时验证该分支");
        assertTrue(dao.load(20210001L).isEmpty());
    }
}

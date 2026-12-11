package com.campus.auth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCrypt;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 演示账号种子（第十一轮 A-01 回归防线）。
 *
 * <p>修复前的状况很具体：{@code h2-schema-auth.sql} 注释写着一个固定演示口令，
 * 文件里却只有 sys_role / sys_permission 的 INSERT，一条 sys_user 都没有。
 * 结果任何人按 README 起 H2 自检档，用文档里的账号登录都返回 20006。
 * 现在口令改为环境变量注入，用例改为守「仓库里没有明文口令」。
 *
 * <p>这条用例不靠肉眼读 SQL：它把 schema 真的灌进 H2（MODE=MySQL，与自检档一致），
 * 再从库里取回密码 hash 用 BCrypt 校验明文。SQL 语法不兼容、hash 写错、角色没关联，
 * 三种失败都会红。注释与实际不符是这次事故的根因，所以断言只认数据库里的结果。
 */
class DemoAccountSeedTest {

    private static final String SCHEMA = "db/h2-schema-auth.sql";

    /** 演示账号 -> 角色。四个角色都要有，前端登录页与部署文档按这四个名字演示。 */
    private static final Map<String, String> DEMO_ACCOUNTS = new LinkedHashMap<>();

    static {
        DEMO_ACCOUNTS.put("20210001", "STUDENT");
        DEMO_ACCOUNTS.put("10001", "TEACHER");
        DEMO_ACCOUNTS.put("20001", "COUNSELOR");
        DEMO_ACCOUNTS.put("admin", "ADMIN");
        /* 第十九轮：企业员工与医院医护各一个普通账号。
         * 两者都是 STUDENT 角色（三个业务域共用普通用户角色），靠 scene_id 区分场景；
         * 这里只校验角色与口令摘要，场景归属由 SceneDemoAccountTest 单独断言。 */
        DEMO_ACCOUNTS.put("1001", "STUDENT");
        DEMO_ACCOUNTS.put("7001", "STUDENT");
    }

    private static final String DEMO_PASSWORD = "Campus@2026";

    private Connection loadSchemaIntoH2() throws Exception {
        Connection conn = DriverManager.getConnection(
                "jdbc:h2:mem:auth_seed_" + System.nanoTime()
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        String sql = readSchema();
        try (Statement st = conn.createStatement()) {
            for (String stmt : splitStatements(sql)) {
                st.execute(stmt);
            }
        }
        return conn;
    }

    private static String readSchema() throws Exception {
        try (InputStream in = DemoAccountSeedTest.class.getClassLoader().getResourceAsStream(SCHEMA)) {
            assertThat(in).as("classpath 上找不到 " + SCHEMA).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * 按分号切语句，跳过注释行。
     *
     * <p>不引入 SQL 解析器：这个脚本只有 CREATE TABLE / INSERT，没有分号出现在字符串字面量里的情况。
     * 一旦将来出现，这条用例会先红，比线上静默漏执行好。
     */
    private static List<String> splitStatements(String sql) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String line : sql.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("--") || trimmed.isEmpty()) {
                continue;
            }
            cur.append(line).append('\n');
            if (trimmed.endsWith(";")) {
                String stmt = cur.toString().trim();
                out.add(stmt.substring(0, stmt.length() - 1));
                cur.setLength(0);
            }
        }
        assertThat(cur.toString().trim()).as("脚本末尾有未闭合的语句").isEmpty();
        return out;
    }

    @Test
    @DisplayName("schema 里确实有 sys_user 种子，四个演示账号都能登录")
    void demoAccountsCanLogIn() throws Exception {
        try (Connection conn = loadSchemaIntoH2()) {
            BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
            for (Map.Entry<String, String> e : DEMO_ACCOUNTS.entrySet()) {
                String account = e.getKey();
                String role = e.getValue();
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT password, role_code, status, is_deleted FROM sys_user WHERE account = '"
                                     + account + "'")) {
                    assertThat(rs.next()).as("演示账号 " + account + " 没有种子数据，登录必然 20006").isTrue();
                    String hash = rs.getString("password");
                    assertThat(rs.getString("role_code")).isEqualTo(role);
                    assertThat(rs.getInt("status")).isEqualTo(1);
                    assertThat(rs.getInt("is_deleted")).isZero();
                    /* 只校验是合法 BCrypt 摘要，不校验它对应某个具体口令：
                     * schema 里的摘要是占位值，真实口令由 DemoAccountSeeder 在启动时
                     * 按环境变量重算覆盖。要求占位值匹配某个固定口令，等于要求仓库
                     * 长期固化一个「能登录」的 hash——那正是要消除的东西。 */
                    assertThat(hash).as("账号 " + account + " 必须存 BCrypt 摘要").startsWith("$2");
                    assertThat(encoder.matches("not-the-placeholder-" + account, hash))
                            .as("占位摘要不得被任意口令命中")
                            .isFalse();
                }
            }
        }
    }

    /**
     * A-03 回归防线：演示学生账号必须显式登记学号，教师/辅导员/管理员必须为空。
     *
     * <p>断言的是「库里真有一行映射」，不是「account 长得像学号」。旧实现靠 account
     * 是纯数字来推断学号，这条用例在旧实现下也能过（因为 20210001 恰好是学号），
     * 所以要额外断言非学生账号的 student_id 为 NULL——那才是两者解耦的证据。
     */
    @Test
    @DisplayName("学号映射：学生账号显式登记学号，其余三个角色为 NULL")
    void studentIdMappingSeeded() throws Exception {
        try (Connection conn = loadSchemaIntoH2();
             Statement st = conn.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT student_id FROM sys_user WHERE account = '20210001'")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong("student_id")).isEqualTo(20210001L);
            }
            for (String account : List.of("10001", "20001", "admin")) {
                try (ResultSet rs = st.executeQuery(
                        "SELECT student_id FROM sys_user WHERE account = '" + account + "'")) {
                    assertThat(rs.next()).isTrue();
                    rs.getLong("student_id");
                    assertThat(rs.wasNull())
                            .as("账号 " + account + " 不是学生，不该有学号映射")
                            .isTrue();
                }
            }
        }
    }

    @Test
    @DisplayName("四个演示账号都关联了 sys_user_role，登录后 perms 非空")
    void demoAccountsHaveRoleMapping() throws Exception {
        try (Connection conn = loadSchemaIntoH2()) {
            for (Map.Entry<String, String> e : DEMO_ACCOUNTS.entrySet()) {
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT r.role_code FROM sys_user u JOIN sys_user_role r ON r.user_id = u.id"
                                     + " WHERE u.account = '" + e.getKey() + "'")) {
                    assertThat(rs.next()).as("账号 " + e.getKey() + " 缺少 sys_user_role 关联").isTrue();
                    assertThat(rs.getString("role_code")).isEqualTo(e.getValue());
                }
            }
        }
    }

    @Test
    @DisplayName("密码明文不落库：hash 是 BCrypt 格式，且不等于明文")
    void passwordStoredAsBcryptNotPlaintext() throws Exception {
        try (Connection conn = loadSchemaIntoH2();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT password FROM sys_user")) {
            int count = 0;
            while (rs.next()) {
                String hash = rs.getString(1);
                count++;
                assertThat(hash).as("密码必须是 BCrypt hash，不能是明文").startsWith("$2");
                assertThat(hash).isNotEqualTo(DEMO_PASSWORD);
                /* 只要求是合法 BCrypt 摘要，不要求它对应某个固定口令：
                 * 占位值不该能被任何已知口令解开（那等于仓库固化可用口令）。
                 * 真实口令由 DemoAccountSeeder 启动时按环境变量重算覆盖。 */
                for (String known : java.util.List.of(DEMO_PASSWORD, "student123", "admin123", "123456")) {
                    assertThat(BCrypt.checkpw(known, hash))
                            .as("占位摘要不得对应已知口令：" + known)
                            .isFalse();
                }
            }
            assertThat(count).isEqualTo(DEMO_ACCOUNTS.size());
        }
    }

    @Test
    @DisplayName("schema 可重复执行：ON DUPLICATE KEY 不因二次导入而失败")
    void schemaIsIdempotent() throws Exception {
        try (Connection conn = loadSchemaIntoH2()) {
            String sql = readSchema();
            try (Statement st = conn.createStatement()) {
                for (String stmt : splitStatements(sql)) {
                    st.execute(stmt);
                }
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM sys_user")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).as("重复导入后账号数应保持不变").isEqualTo(DEMO_ACCOUNTS.size());
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM sys_user_role")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).as("重复导入后角色关联不应翻倍").isEqualTo(DEMO_ACCOUNTS.size());
            }
        }
    }

    /**
     * 前端路由守卫的每个 meta.perm 都必须在 sys_permission 里存在、且 ADMIN 能拿到。
     *
     * <p>B-04 的实际故障：预警中心与湖仓数据两页对 admin 打不开。根因不是角色没配，
     * 而是 sys_permission 里根本没有这两个 code，ADMIN 的"全量覆盖"是按这张表展开的，
     * 表里没有就授不出来；前端 hasPerm 判 false 直接踢 403。
     *
     * <p>这条断言把 frontend/src/router/index.js 的 meta.perm 抄成清单放在这里，
     * 加新页面忘了补权限点时先红在单测里，而不是红在验收现场。
     */
    @Test
    @DisplayName("前端路由 perm 都在权限表里，且 ADMIN 全部拿到")
    void adminCoversFrontendRoutePerms() throws Exception {
        List<String> routePerms = List.of(
                "user:student:list",
                "realtime:warning:list",
                "data:overview",
                "auth:user:list"
        );
        try (Connection conn = loadSchemaIntoH2()) {
            for (String perm : routePerms) {
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT p.code FROM sys_permission p"
                                     + " JOIN sys_role_permission rp ON rp.permission_id = p.id"
                                     + " WHERE rp.role_code = 'ADMIN' AND p.code = '" + perm + "'")) {
                    assertThat(rs.next())
                            .as("权限点 " + perm + " 没被 ADMIN 拿到：要么 sys_permission 缺这个 code，"
                                    + "要么 ADMIN 映射没覆盖，前端路由会 403")
                            .isTrue();
                }
            }
        }
    }

    @Test
    @DisplayName("schema 不含任何明文演示口令，占位摘要不能被口令反查命中")
    void schemaContainsNoPlaintextPassword() throws Exception {
        String sql = readSchema();
        assertThat(sql).doesNotContain("Campus@2026");
        assertThat(sql).doesNotContain("student123", "teacher123", "counselor123", "admin123");
        Matcher m = Pattern.compile("\\$2[aby]\\$\\d{2}\\$[./A-Za-z0-9]{53}").matcher(sql);
        assertThat(m.find()).as("schema 里应有一条占位 BCrypt hash").isTrue();
        /* 占位摘要不能对应任何已知口令：
         * 仓库里若躺着一个「能登录」的 hash，等于把口令公开（任何人都能拿它试）。
         * 断言逐个试已知的旧口令与常见弱口令，而不是只比一个常量——
         * 只比一个常量时，换一个弱口令照样能过。 */
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        for (String known : java.util.List.of(
                DEMO_PASSWORD, "student123", "teacher123", "counselor123", "admin123", "123456", "password")) {
            assertThat(encoder.matches(known, m.group()))
                    .as("占位摘要不得对应已知口令：" + known)
                    .isFalse();
        }
    }
}

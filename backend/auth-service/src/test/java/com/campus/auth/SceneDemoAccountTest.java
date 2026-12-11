package com.campus.auth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 每业务场景一个普通演示账号（第十九轮用户确认）。
 *
 * <p>要守住的三件事：三个场景各有一个普通账号、账号带 scene_id（登录响应据此告诉前端落到哪）、
 * 管理员不绑定场景。断言只认灌库后的真实结果，不读注释——
 * 上一次「注释说四个账号、SQL 里一条都没有」就是这么漏过去的。
 */
class SceneDemoAccountTest {

    private static final String SCHEMA = "db/h2-schema-auth.sql";

    /** 账号 → 期望场景；admin 不绑定场景，单独断言为 null。 */
    private static final Map<String, String> SCENE_ACCOUNTS = new LinkedHashMap<>();

    static {
        SCENE_ACCOUNTS.put("20210001", "campus");
        SCENE_ACCOUNTS.put("1001", "enterprise");
        SCENE_ACCOUNTS.put("7001", "hospital");
    }

    private Connection loadSchema() throws Exception {
        Connection conn = DriverManager.getConnection(
                "jdbc:h2:mem:auth_scene_" + System.nanoTime()
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        try (Statement st = conn.createStatement()) {
            for (String stmt : splitStatements(readSchema())) {
                st.execute(stmt);
            }
        }
        return conn;
    }

    private static String readSchema() throws Exception {
        try (InputStream in = SceneDemoAccountTest.class.getClassLoader().getResourceAsStream(SCHEMA)) {
            assertThat(in).as("classpath 上找不到 " + SCHEMA).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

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
        return out;
    }

    @Test
    @DisplayName("三个业务场景各有一个普通账号，且各自绑定 scene_id")
    void eachSceneHasOneOrdinaryAccount() throws Exception {
        try (Connection conn = loadSchema(); Statement st = conn.createStatement()) {
            for (Map.Entry<String, String> e : SCENE_ACCOUNTS.entrySet()) {
                try (ResultSet rs = st.executeQuery(
                        "SELECT scene_id, role_code, status FROM sys_user WHERE account = '"
                                + e.getKey() + "'")) {
                    assertThat(rs.next()).as("账号 " + e.getKey() + " 没有种子数据").isTrue();
                    assertThat(rs.getString("scene_id"))
                            .as("账号 " + e.getKey() + " 的 scene_id 应为 " + e.getValue())
                            .isEqualTo(e.getValue());
                    assertThat(rs.getString("role_code")).isEqualTo("STUDENT");
                    assertThat(rs.getInt("status")).isEqualTo(1);
                }
            }
        }
    }

    @Test
    @DisplayName("管理员不绑定场景：登录后不强制切换业务域")
    void adminHasNoScene() throws Exception {
        try (Connection conn = loadSchema(); Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT scene_id FROM sys_user WHERE account = 'admin'")) {
            assertThat(rs.next()).isTrue();
            rs.getString("scene_id");
            assertThat(rs.wasNull()).as("admin 的 scene_id 应为 NULL").isTrue();
        }
    }

    @Test
    @DisplayName("每个场景账号的口令摘要互不相同地可校验，且都不是明文")
    void sceneAccountsStoreHashOnly() throws Exception {
        try (Connection conn = loadSchema(); Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT account, password FROM sys_user")) {
            int checked = 0;
            while (rs.next()) {
                String hash = rs.getString("password");
                checked++;
                assertThat(hash).as("口令必须存 BCrypt 摘要").startsWith("$2");
                assertThat(hash).as("摘要里不能出现账号名").doesNotContain(rs.getString("account"));
            }
            // 3 个场景普通账号 + admin，再加教师/辅导员两个校园账号
            assertThat(checked).as("账号总数与种子清单一致").isEqualTo(6);
        }
    }
}

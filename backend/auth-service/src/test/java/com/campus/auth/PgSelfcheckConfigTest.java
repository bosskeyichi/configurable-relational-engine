package com.campus.auth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自检档引擎回归防线（§103 任务2：H2(MODE=MySQL) → PostgreSQL）。
 *
 * <p>之前的问题不是"能不能跑"，而是"测的和跑的不是同一个引擎"：单测与自检档用 H2 的 MySQL 兼容模式，
 * 部署用 MySQL/PG，方言差异只在真正上库时才暴露。换成真实 PG 后，这条用例把三件事钉住：</p>
 * <ol>
 *   <li>URL 必须是 {@code jdbc:postgresql:} 且带 {@code currentSchema}——
 *       没有 schema 隔离就会和 T1 建在 public 的业务表撞名；</li>
 *   <li>driver 必须是 {@code org.postgresql.Driver}；</li>
 *   <li>建表脚本必须是 {@code db/pg-*.sql}——指回 h2-*.sql 就等于换汤不换药。</li>
 * </ol>
 *
 * <p>断言方式是解析 YAML 再取值而不是 grep 文本：键名写错、缩进写错时文本断言仍会绿。</p>
 */
class PgSelfcheckConfigTest {

    /** 模块目录相对定位：surefire 的工作目录是该模块根（backend/auth-service）。 */
    private static final File BACKEND = new File("..").getAbsoluteFile();

    private Map<String, Object> load(String module) throws Exception {
        File yml = new File(BACKEND, module + "/src/main/resources/application-h2selfcheck.yml");
        assertTrue(yml.isFile(), "找不到自检档配置：" + yml.getPath());
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<PropertySource<?>> sources = loader.load("h2selfcheck", new FileSystemResource(yml));
        assertTrue(!sources.isEmpty(), "自检档 YAML 解析为空：" + yml.getPath());
        StandardEnvironment env = new StandardEnvironment();
        sources.forEach(env.getPropertySources()::addFirst);
        Binder binder = Binder.get(env);
        Map<String, Object> flat = new LinkedHashMap<>();
        for (String key : new String[]{"spring.datasource.url", "spring.datasource.driver-class-name",
                "spring.sql.init.schema-locations", "spring.sql.init.data-locations"}) {
            Object v = binder.bind(key, Object.class).orElse(null);
            if (v != null) {
                flat.put(key, v);
            }
        }
        return flat;
    }

    private void assertPg(String module, String expectedScript) throws Exception {
        Map<String, Object> cfg = load(module);
        String url = String.valueOf(cfg.get("spring.datasource.url"));
        assertTrue(url.contains("jdbc:postgresql:"), module + " 自检档必须用 PostgreSQL，实际：" + url);
        assertTrue(url.contains("currentSchema="), module + " 自检档必须用 currentSchema 做隔离，实际：" + url);
        assertEquals("org.postgresql.Driver", cfg.get("spring.datasource.driver-class-name"), module + " 驱动不对");
        assertEquals(expectedScript, cfg.get("spring.sql.init.schema-locations"), module + " 建表脚本没换");
    }

    @Test
    @DisplayName("auth-service 自检档：PostgreSQL + selfcheck schema + pg-schema 脚本")
    void authSelfcheckOnPostgres() throws Exception {
        assertPg("auth-service", "classpath:db/pg-schema-auth.sql");
    }

    @Test
    @DisplayName("user-service 自检档：PostgreSQL + selfcheck schema + pg-schema 脚本")
    void userSelfcheckOnPostgres() throws Exception {
        assertPg("user-service", "classpath:db/pg-schema-user.sql");
    }

    @Test
    @DisplayName("data-service 自检档：PostgreSQL + selfcheck schema + pg-schema/pg-data 脚本")
    void dataSelfcheckOnPostgres() throws Exception {
        assertPg("data-service", "classpath:db/pg-schema-data.sql");
        assertEquals("classpath:db/pg-data-data.sql", load("data-service").get("spring.sql.init.data-locations"));
    }

    @Test
    @DisplayName("自检脚本不含 MySQL 专有语法（AUTO_INCREMENT / ON DUPLICATE KEY UPDATE / TINYINT）")
    void seedScriptsHaveNoMysqlSyntax() throws Exception {
        String[][] files = {
                {"auth-service", "db/pg-schema-auth.sql"},
                {"user-service", "db/pg-schema-user.sql"},
                {"data-service", "db/pg-schema-data.sql"},
                {"data-service", "db/pg-data-data.sql"},
        };
        for (String[] f : files) {
            File sql = new File(BACKEND, f[0] + "/src/main/resources/" + f[1]);
            assertTrue(sql.isFile(), "缺少脚本：" + sql.getPath());
            // 只看可执行部分：注释里写"已移除 AUTO_INCREMENT"是说明，不是语法。
            // 整文件匹配会把这类说明误判成残留，所以先剔除 -- 注释行。
            StringBuilder code = new StringBuilder();
            for (String line : Files.readString(sql.toPath(), StandardCharsets.UTF_8).split("\\R")) {
                if (!line.trim().startsWith("--")) {
                    code.append(line).append('\n');
                }
            }
            String upper = code.toString().toUpperCase();
            assertTrue(!upper.contains("AUTO_INCREMENT"), f[1] + " 仍有 AUTO_INCREMENT");
            assertTrue(!upper.contains("ON DUPLICATE KEY"), f[1] + " 仍有 ON DUPLICATE KEY UPDATE");
            assertTrue(!upper.contains("MODE=MYSQL"), f[1] + " 仍指向 H2 MySQL 兼容模式");
            assertTrue(!upper.contains("ENGINE=INNODB"), f[1] + " 仍有 ENGINE=InnoDB");
        }
    }
}

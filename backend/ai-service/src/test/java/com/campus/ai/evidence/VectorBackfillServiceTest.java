package com.campus.ai.evidence;

import com.campus.ai.config.AiProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 语义向量回填（§104 E2-4 附加①）。
 *
 * <p>两处用真件：嵌入走真实 HTTP（桩一个 Ollama 返回 1024 维），入库走真实
 * {@link PgVectorStore}（JDBC 连接用动态代理桩住，记录实际执行的 SQL 与参数）。
 * 这样验的是"文本→向量→SQL 参数"整条路径，而不是只验判空。
 */
class VectorBackfillServiceTest {

    private HttpServer ollama;

    @AfterEach
    void stop() {
        if (ollama != null) {
            ollama.stop(0);
            ollama = null;
        }
    }

    /** 桩 Ollama：返回 1024 维向量；文本含 "BOOM" 时返回 500。 */
    private OllamaEmbeddingClient embedding() {
        try {
            ollama = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ollama.createContext("/api/embeddings", ex -> {
                String reqBody = new String(ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                if (reqBody.contains("BOOM")) {
                    ex.sendResponseHeaders(500, -1);
                    ex.close();
                    return;
                }
                StringBuilder sb = new StringBuilder("{\"embedding\":[");
                for (int i = 0; i < 1024; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(i % 7 == 0 ? "0.5" : "0.1");
                }
                sb.append("]}");
                byte[] b = sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            ollama.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        AiProperties props = new AiProperties();
        props.setBaseUrl("http://127.0.0.1:" + ollama.getAddress().getPort());
        return new OllamaEmbeddingClient(props, new ObjectMapper(),
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build(),
                Duration.ofSeconds(10), OllamaEmbeddingClient.DEFAULT_MODEL);
    }

    /** 记录 SQL 与参数的 JDBC 桩。 */
    private static final class RecordingSql {
        final List<String> sqls = new ArrayList<>();
        final List<Map<Integer, Object>> params = new ArrayList<>();

        DataSource dataSource() {
            InvocationHandler psHandler = (proxy, method, args) -> {
                switch (method.getName()) {
                    case "setString" -> params.get(params.size() - 1).put((Integer) args[0], args[1]);
                    case "setLong" -> params.get(params.size() - 1).put((Integer) args[0], args[1]);
                    case "setDouble" -> params.get(params.size() - 1).put((Integer) args[0], args[1]);
                    case "setInt" -> params.get(params.size() - 1).put((Integer) args[0], args[1]);
                    case "executeUpdate", "executeQuery" -> {
                        return method.getName().equals("executeUpdate") ? 1 : emptyResult();
                    }
                    default -> {
                    }
                }
                return null;
            };
            InvocationHandler connHandler = (proxy, method, args) -> {
                if ("prepareStatement".equals(method.getName())) {
                    sqls.add((String) args[0]);
                    params.add(new LinkedHashMap<>());
                    return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                            new Class<?>[]{PreparedStatement.class}, psHandler);
                }
                if ("close".equals(method.getName())) {
                    return null;
                }
                return null;
            };
            return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                    new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                        if ("getConnection".equals(method.getName())) {
                            return Proxy.newProxyInstance(Connection.class.getClassLoader(),
                                    new Class<?>[]{Connection.class}, connHandler);
                        }
                        return null;
                    });
        }
    }

    private static java.sql.ResultSet emptyResult() {
        return (java.sql.ResultSet) Proxy.newProxyInstance(
                java.sql.ResultSet.class.getClassLoader(),
                new Class<?>[]{java.sql.ResultSet.class},
                (proxy, method, args) -> "next".equals(method.getName()) ? false : null);
    }

    @Test
    @DisplayName("真实链路：1024 维向量按 pgvector 字面量写入，参数含租户/类型/id")
    void writesRealVector() {
        RecordingSql sql = new RecordingSql();
        VectorBackfillService svc = new VectorBackfillService(embedding(),
                new PgVectorStore(sql.dataSource(), 1024));

        VectorBackfillService.BackfillResult r = svc.backfill(List.of(
                new VectorBackfillService.NodeInput("default", "Student", 1L, "Student 机器学习 算法社")));

        assertTrue(r.ok());
        assertEquals(1, r.succeeded());
        assertEquals(1, sql.sqls.size());
        assertTrue(sql.sqls.get(0).contains("ON CONFLICT"), "必须是 upsert，重算要覆盖");
        String literal = String.valueOf(sql.params.get(0).get(4));
        assertTrue(literal.startsWith("[") && literal.endsWith("]"));
        assertEquals(1024, literal.split(",").length, "实测模型 1024 维，不能截断");
        assertEquals("default", sql.params.get(0).get(1));
        assertEquals("Student", sql.params.get(0).get(2));
        assertEquals(1L, sql.params.get(0).get(3));
    }

    @Test
    @DisplayName("嵌入服务不可用时立刻停手：已入库的保留计数，剩下的不再逐条重试")
    void stopsWhenEmbeddingDown() {
        RecordingSql sql = new RecordingSql();
        VectorBackfillService svc = new VectorBackfillService(embedding(),
                new PgVectorStore(sql.dataSource(), 1024));

        VectorBackfillService.BackfillResult r = svc.backfill(List.of(
                new VectorBackfillService.NodeInput("default", "Student", 1L, "正常文本"),
                new VectorBackfillService.NodeInput("default", "Student", 2L, "BOOM 触发失败"),
                new VectorBackfillService.NodeInput("default", "Student", 3L, "还会失败")));

        // 第 1 条已入库；第 2 条 500 → 判定嵌入整体不可用，不再尝试第 3 条。
        assertEquals(1, r.succeeded());
        assertEquals(2, r.failed());
        assertFalse(r.ok());
        assertTrue(r.embeddingUnavailable(), "500 是服务级故障，不是某条文本的问题");
        assertNotNull(r.unavailableReason());
        assertEquals(1, sql.sqls.size(), "停手后不应再产生 SQL");
    }

    @Test
    @DisplayName("维数不匹配立刻停手：每条都会一样地失败，继续跑没有信息量")
    void stopsOnDimensionMismatch() {
        RecordingSql sql = new RecordingSql();
        VectorBackfillService svc = new VectorBackfillService(embedding(),
                new PgVectorStore(sql.dataSource(), 8));

        VectorBackfillService.BackfillResult r = svc.backfill(List.of(
                new VectorBackfillService.NodeInput("default", "Student", 1L, "a"),
                new VectorBackfillService.NodeInput("default", "Student", 2L, "b")));

        assertEquals(0, r.succeeded());
        assertTrue(r.embeddingUnavailable(), "维数不一致是配置级故障，必须整体标停");
        assertTrue(r.unavailableReason().contains("DDL"));
    }

    @Test
    @DisplayName("语义文本排除身份字段：姓名/学号不进 embedding 输入")
    void excludesIdentityFields() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("name", "张三");
        props.put("studentNo", "2023001");
        props.put("interestTags", "机器学习,算法");

        String text = VectorBackfillService.semanticText("Student", "学生画像", props);

        assertFalse(text.contains("张三"), "姓名不能进 embedding，否则相似度变成身份匹配");
        assertFalse(text.contains("2023001"));
        assertTrue(text.contains("interestTags"));
    }

    @Test
    @DisplayName("分组关系属性必须保留：否则同类节点向量会塌缩成同一个值")
    void keepsGroupingFields() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("name", "学生509");
        props.put("deptId", "5");
        props.put("deptName", "机械工程学院");
        props.put("classId", "2009");
        props.put("grade", "2021");
        props.put("potentialScore", 87);
        props.put("activityLevel", "LOW");

        String text = VectorBackfillService.semanticText("Student", null, props);

        // 身份：排除
        assertFalse(text.contains("学生509"), "姓名不进 embedding");
        // 分组：保留，且必须带值——只有键名没有值等于没写
        assertTrue(text.contains("deptId=5"), "院系 id 是分组属性，必须保留，实际: " + text);
        assertTrue(text.contains("classId=2009"), "班级 id 是分组属性，必须保留，实际: " + text);
        assertTrue(text.contains("deptName=机械工程学院"), "院系名是分组标签，不是人名，必须保留");
        assertTrue(text.contains("grade=2021"));
        assertTrue(text.contains("potentialScore=87"));
    }

    @Test
    @DisplayName("不同分组属性的同类节点必须得到不同语义文本（这正是向量去重率的意义）")
    void distinctGroupsProduceDistinctText() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("name", "学生1");
        a.put("deptId", "1");
        a.put("classId", "2001");
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("name", "学生2");
        b.put("deptId", "3");
        b.put("classId", "2007");

        String ta = VectorBackfillService.semanticText("Student", null, a);
        String tb = VectorBackfillService.semanticText("Student", null, b);

        assertFalse(ta.equals(tb), "不同院系/班级的学生，语义文本必须不同");
    }

    @Test
    @DisplayName("身份字段判定：人名/学号/联系方式排除，分组与业务属性保留")
    void identityFieldBoundary() {
        // 排除
        for (String k : new String[]{"name", "studentName", "realName", "studentNo",
                "phone", "email", "idCard", "mobile", "id"}) {
            assertTrue(VectorBackfillService.isIdentityField(k), k + " 应判为身份字段");
        }
        // 保留：分组与关系
        for (String k : new String[]{"deptId", "classId", "deptName", "categoryName",
                "grade", "title", "credit", "activityLevel", "potentialScore", "room"}) {
            assertFalse(VectorBackfillService.isIdentityField(k), k + " 不该被判成身份字段");
        }
    }

    @Test
    @DisplayName("空文本与超长文本拒绝，不截断（截断后代表的是前半段）")
    void rejectsBadText() {
        assertThrows(IllegalArgumentException.class,
                () -> new VectorBackfillService.NodeInput("default", "Student", 1L, " "));
        assertThrows(IllegalArgumentException.class,
                () -> new VectorBackfillService.NodeInput("default", "Student", 1L,
                        "x".repeat(VectorBackfillService.MAX_TEXT_LENGTH + 1)));
    }

    @Test
    @DisplayName("空批次返回空结果，不报错")
    void emptyBatch() {
        RecordingSql sql = new RecordingSql();
        VectorBackfillService.BackfillResult r = new VectorBackfillService(embedding(),
                new PgVectorStore(sql.dataSource(), 1024)).backfill(List.of());
        assertEquals(0, r.succeeded());
        assertTrue(r.ok());
        assertTrue(sql.sqls.isEmpty());
    }
}

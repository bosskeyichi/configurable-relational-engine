package com.campus.notify;

import com.campus.notify.config.NotifyProperties;
import com.campus.notify.dao.NoticeTemplateDao;
import com.campus.notify.domain.NoticeTemplate;
import com.campus.notify.service.TemplateService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模板服务测试。
 *
 * <p>这些用例不启动 Spring 容器，也不连 DB：{@link NoticeTemplateDao} 被替换成查不到任何
 * 数据的最小实现，用来验证"DB 与 Nacos 都没有时仍能靠内置模板发出可读内容"这条兜底路径。
 * 兜底路径平时不走到，恰恰是上线后最容易忽然失效的地方。
 */
class TemplateServiceTest {

    /** 永远查不到数据的 DAO，用于验证兜底 */
    private static class EmptyDao extends NoticeTemplateDao {
        EmptyDao() {
            super(new JdbcTemplate());
        }

        @Override
        public List<NoticeTemplate> listAll() {
            return List.of();
        }

        @Override
        public NoticeTemplate findByCode(String templateCode) {
            return null;
        }

        @Override
        public void upsert(NoticeTemplate t) {
            // 测试不写库
        }
    }

    private TemplateService service() {
        return new TemplateService(new EmptyDao(), "", "campus-notify-templates.yml", "DEFAULT_GROUP");
    }

    @Test
    @DisplayName("DB 为空时列表回落到内置模板，不会返回空列表")
    void listFallsBackToBuiltin() {
        List<NoticeTemplate> list = service().list();
        assertFalse(list.isEmpty(), "内置模板应至少包含预警与欢迎模板");
        assertTrue(list.stream().anyMatch(t -> "WARNING_NOTIFY".equals(t.getTemplateCode())));
        assertEquals("BUILTIN", list.get(0).getSource());
    }

    @Test
    @DisplayName("get 能取到内置模板，未知 code 返回 null")
    void getBuiltinAndUnknown() {
        assertNotNull(service().get("WARNING_NOTIFY"));
        assertEquals(null, service().get("NOT_EXIST_CODE"));
    }

    @Test
    @DisplayName("变量渲染：{name} 被替换，缺失变量原样保留便于排查")
    void renderReplacesKnownVars() {
        TemplateService s = service();
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("studentName", "张三");
        vars.put("days", 3);
        String out = s.render("学生 {studentName} 连续 {days} 天消费过低，规则 {missing} 待补", vars);
        assertTrue(out.contains("张三"));
        assertTrue(out.contains("连续 3 天"));
        assertTrue(out.contains("{missing}"), "未提供��变量应原样保留");
    }

    @Test
    @DisplayName("渲染 null 模板返回空串而不是抛异常")
    void renderNullTemplate() {
        assertEquals("", service().render(null, Map.of()));
    }

    @Test
    @DisplayName("Nacos 地址为空时 update 降级为 DB 生效并如实标注来源")
    void updateWithoutNacosFallsBackToDb() {
        NoticeTemplate t = new NoticeTemplate();
        t.setTemplateCode("WARNING_NOTIFY");
        t.setTitle("新标题");
        t.setContent("新内容 {studentName}");
        t.setChannels(List.of("INBOX"));
        NoticeTemplate result = service().update(t);
        assertEquals("DB", result.getSource(), "Nacos 不可用时应标注为 DB，避免排查误判");
    }

    @Test
    @DisplayName("Properties 的 JWT 密钥默认值为空（强制环境变量注入）")
    void jwtSecretHasNoDefault() {
        NotifyProperties props = new NotifyProperties();
        assertTrue(props.getJwt().getSecret() == null || props.getJwt().getSecret().isBlank(),
                "密钥不得有内置默认值，否则等于把签名密钥写进代码");
    }
}

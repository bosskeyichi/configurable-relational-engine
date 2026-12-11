package com.campus.notify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 端到端冒烟：真实启动 Spring 上下文，走完整 HTTP 链路。
 *
 * <p>运行环境刻意是 H2 + 无 Redis + 无 Kafka：这三个中间件在演示机器上不一定常驻，
 * 如果只有"全组件就绪"才能跑通，那么 CI 与 lite 档都会失去保护。
 * Redis 缺失时未读数走查库降级路径，这条路径必须被验证，否则线上 Redis 抖动就会白屏。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class NotificationSmokeTest {

    private static final String INTERNAL = "test-internal-token";

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("服务能启动，未读数默认全 0")
    void unreadCountStartsAtZero() throws Exception {
        mockMvc.perform(get("/api/notify/unread-count").header("X-User-Id", "20210001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.byType.WARNING").value(0))
                .andExpect(jsonPath("$.data.byType.NOTICE").value(0))
                .andExpect(jsonPath("$.data.byType.SYSTEM").value(0));
    }

    @Test
    @DisplayName("缺少 X-User-Id 时返回 30001，而不是当成匿名用户放行")
    void missingUserHeaderRejected() throws Exception {
        mockMvc.perform(get("/api/notify/unread-count"))
                .andExpect(jsonPath("$.code").value(30001));
    }

    @Test
    @DisplayName("§7.6 发送通知：无令牌拒绝，内部令牌可通过")
    void sendRequiresTokenOrAdmin() throws Exception {
        String body = "{\"templateCode\":\"WARNING_NOTIFY\",\"receiverIds\":[20210001],"
                + "\"channels\":[\"INBOX\",\"WS\"],\"vars\":{\"studentName\":\"张三\",\"days\":3}}";
        mockMvc.perform(post("/api/notify/send").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(30002));

        mockMvc.perform(post("/api/notify/send").header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.accepted").value(1))
                .andExpect(jsonPath("$.data.channelResult.INBOX").value("OK"))
                .andExpect(jsonPath("$.data.sendId").exists());
    }

    @Test
    @DisplayName("邮件渠道在未开启时如实返回 SKIPPED，而不是伪装成功")
    void emailChannelIsSkipped() throws Exception {
        String body = "{\"templateCode\":\"WELCOME\",\"receiverIds\":[20210002],"
                + "\"channels\":[\"INBOX\",\"EMAIL\"],\"vars\":{\"userName\":\"李四\"}}";
        mockMvc.perform(post("/api/notify/send").header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.channelResult.EMAIL").value("SKIPPED"))
                .andExpect(jsonPath("$.data.channelResult.WS").value("SKIPPED"));
    }

    @Test
    @DisplayName("发送后未读数递增，消息列表可读到模板渲染后的内容")
    void sendThenMessageVisible() throws Exception {
        String userId = "20210003";
        String body = "{\"templateCode\":\"WARNING_NOTIFY\",\"receiverIds\":[" + userId + "],"
                + "\"vars\":{\"studentName\":\"王五\",\"days\":4}}";
        mockMvc.perform(post("/api/notify/send").header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(0));

        mockMvc.perform(get("/api/notify/unread-count").header("X-User-Id", userId))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.byType.WARNING").value(1));

        mockMvc.perform(get("/api/notify/messages").header("X-User-Id", userId))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.records[0].msgType").value("WARNING"))
                .andExpect(jsonPath("$.data.records[0].title").value("困难学生预警"))
                .andExpect(jsonPath("$.data.records[0].read").value(false));
    }

    @Test
    @DisplayName("§7.4 标记已读后未读数递减，出参带 unreadTotal")
    void markReadDecrements() throws Exception {
        String userId = "20210004";
        mockMvc.perform(post("/api/notify/send").header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"templateCode\":\"SYSTEM_NOTICE\",\"receiverIds\":[" + userId + "],"
                                + "\"vars\":{\"content\":\"维护通知\"}}"))
                .andExpect(jsonPath("$.code").value(0));

        String msgId = com.jayway.jsonpath.JsonPath.read(
                mockMvc.perform(get("/api/notify/messages").header("X-User-Id", userId))
                        .andReturn().getResponse().getContentAsString(),
                "$.data.records[0].msgId");

        mockMvc.perform(put("/api/notify/messages/" + msgId + "/read").header("X-User-Id", userId))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.unreadTotal").value(0));
    }

    @Test
    @DisplayName("标记别人的消息返回 40002（按 msgId+用户定位，不是只按 msgId）")
    void cannotReadOthersMessage() throws Exception {
        mockMvc.perform(post("/api/notify/send").header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"templateCode\":\"SYSTEM_NOTICE\",\"receiverIds\":[20210005],"
                                + "\"vars\":{\"content\":\"私有消息\"}}"))
                .andExpect(jsonPath("$.code").value(0));

        String msgId = com.jayway.jsonpath.JsonPath.read(
                mockMvc.perform(get("/api/notify/messages").header("X-User-Id", "20210005"))
                        .andReturn().getResponse().getContentAsString(),
                "$.data.records[0].msgId");

        mockMvc.perform(put("/api/notify/messages/" + msgId + "/read").header("X-User-Id", "20210099"))
                .andExpect(jsonPath("$.code").value(40002));
    }

    @Test
    @DisplayName("§7.5 全部已读：返回变更条数且未读清零")
    void markAllReadClears() throws Exception {
        String userId = "20210006";
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/notify/send").header("X-Internal-Token", INTERNAL)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"templateCode\":\"SYSTEM_NOTICE\",\"receiverIds\":[" + userId + "],"
                            + "\"vars\":{\"content\":\"通知" + i + "\"}}"));
        }
        mockMvc.perform(get("/api/notify/unread-count").header("X-User-Id", userId))
                .andExpect(jsonPath("$.data.total").value(2));

        mockMvc.perform(put("/api/notify/messages/read-all").header("X-User-Id", userId)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.changed").value(2))
                .andExpect(jsonPath("$.data.unreadTotal").value(0));
    }

    @Test
    @DisplayName("§7.7 模板列表：无 DB 数据时回落内置模板")
    void templatesFallBackToBuiltin() throws Exception {
        mockMvc.perform(get("/api/admin/notify/templates"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].templateCode").exists());
    }

    @Test
    @DisplayName("§7.7 修改模板：无权限拒绝，内部令牌可改并标注来源")
    void updateTemplateRequiresPermission() throws Exception {
        // 刻意用一个新建的模板 code，而不是改 WARNING_NOTIFY：
        // 改内置模板会污染同一 Spring 上下文里其他用例（模板是共享状态），
        // 这类"测试之间互相踩"的问题在生产里表现为"改了模板后别的通知内容也变了"。
        String body = "{\"templateCode\":\"CUSTOM_TEST_TPL\",\"title\":\"自定义提醒\","
                + "\"content\":\"学生 {studentName} 需要关注\",\"channels\":[\"INBOX\",\"WS\"]}";
        mockMvc.perform(put("/api/admin/notify/templates")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(30002));

        mockMvc.perform(put("/api/admin/notify/templates").header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].templateCode").value("CUSTOM_TEST_TPL"))
                .andExpect(jsonPath("$.data[0].source").value("DB"));
    }

    @Test
    @DisplayName("未知模板 code 返回 60011")
    void unknownTemplateRejected() throws Exception {
        mockMvc.perform(post("/api/notify/send").header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"templateCode\":\"NO_SUCH_TPL\",\"receiverIds\":[20210007]}"))
                .andExpect(jsonPath("$.code").value(60011));
    }

    @Test
    @DisplayName("预警消息的 msgType 必须是 WARNING（不能落到 NOTICE，否则前端预警红点不亮）")
    void warningTemplateProducesWarningType() throws Exception {
        String userId = "20210008";
        mockMvc.perform(post("/api/notify/send").header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"templateCode\":\"WARNING_NOTIFY\",\"receiverIds\":[" + userId + "],"
                                + "\"vars\":{\"studentName\":\"赵六\",\"days\":5}}"))
                .andExpect(jsonPath("$.code").value(0));

        mockMvc.perform(get("/api/notify/unread-count").header("X-User-Id", userId))
                .andExpect(jsonPath("$.data.byType.WARNING").value(1))
                .andExpect(jsonPath("$.data.byType.NOTICE").value(0));
    }

    @Test
    @DisplayName("WebSocket 握手：无 token 返回 401，不建立匿名连接")
    void wsHandshakeRequiresToken() throws Exception {
        mockMvc.perform(get("/ws/notify"))
                .andExpect(status().isUnauthorized());
    }
}

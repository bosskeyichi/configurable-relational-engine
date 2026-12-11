package com.campus.notify.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 点对点消息的场景隔离契约（不起容器：这条断言讲的是「查询条件带没带 scene_id」，
 * 与鉴权、序列化无关）。
 *
 * <p>为什么值得单独测：三场景各有自己的通讯录，校园的张三和企业的张三是两个不同的人。
 * 漏掉 scene_id 条件时，两个场景的消息会混在同一个会话里——这种错在单场景演示下
 * 完全看不出来，只有切场景才暴露。
 */
class DirectMessageSceneIsolationTest {

    /** 用假的 DAO 记录收到的 sceneId，验证服务层把它原样透传。 */
    @Test
    @DisplayName("会话查询必须带上调用方场景，不能省略")
    void conversationCarriesScene() {
        CapturingDao dao = new CapturingDao();
        DirectMessageService service = new DirectMessageService(dao, null, null);

        service.conversation("enterprise", 9L, 10L, 1, 20);
        assertEquals("enterprise", dao.lastScene, "会话查询必须带 scene_id，否则三场景消息串在一起");
        assertEquals(9L, dao.lastSelf);
        assertEquals(10L, dao.lastPeer);
    }

    @Test
    @DisplayName("未读数同样按场景收敛")
    void unreadCarriesScene() {
        CapturingDao dao = new CapturingDao();
        DirectMessageService service = new DirectMessageService(dao, null, null);

        service.unreadTotal("hospital", 11L);
        assertEquals("hospital", dao.lastScene, "未读数必须按场景收敛");
    }

    /** 只记录入参的 DAO 替身。 */
    private static final class CapturingDao extends DirectMessageDao {
        String lastScene;
        long lastSelf;
        long lastPeer;

        CapturingDao() {
            super(null);
        }

        @Override
        public List<Map<String, Object>> conversation(String sceneId, long selfId, long peerId,
                                                      int offset, int size) {
            this.lastScene = sceneId;
            this.lastSelf = selfId;
            this.lastPeer = peerId;
            return List.of();
        }

        @Override
        public int unreadTotal(String sceneId, long selfId) {
            this.lastScene = sceneId;
            this.lastSelf = selfId;
            return 0;
        }
    }
}

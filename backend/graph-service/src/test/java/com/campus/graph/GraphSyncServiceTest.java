package com.campus.graph;

import com.campus.graph.common.BizException;
import com.campus.graph.config.GraphProperties;
import com.campus.graph.dao.InMemoryGraphStore;
import com.campus.graph.domain.NodeType;
import com.campus.graph.dto.GraphSyncMessage;
import com.campus.graph.dto.SyncResultVO;
import com.campus.graph.service.GraphSyncService;
import com.campus.graph.support.FakeGraphResultDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 图同步服务测试：验证"单写者闸门"的四条约束
 * —— 白名单、边数上限、幂等、审计。
 */
class GraphSyncServiceTest {

    private InMemoryGraphStore store;
    private FakeGraphResultDao resultDao;
    private GraphSyncService service;

    @BeforeEach
    void setUp() {
        store = new InMemoryGraphStore();
        resultDao = new FakeGraphResultDao();
        service = new GraphSyncService(store, resultDao, new GraphProperties());
    }

    private GraphSyncMessage msg(String type, String id, String... relToPairs) {
        GraphSyncMessage m = new GraphSyncMessage();
        m.setOp("UPSERT");
        m.setNodeType(type);
        m.setNodeId(id);
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("name", "测试节点");
        m.setProps(props);
        for (int i = 0; i + 1 < relToPairs.length; i += 2) {
            GraphSyncMessage.EdgeSpec spec = new GraphSyncMessage.EdgeSpec();
            spec.setType(relToPairs[i]);
            spec.setTo(relToPairs[i + 1]);
            m.getEdges().add(spec);
        }
        return m;
    }

    @Test
    @DisplayName("UPSERT：节点与边都写入成功，并留下审计记录")
    void upsertWritesNodeAndEdges() {
        store.upsertNode(NodeType.COURSE, "1001", Map.of("name", "高等数学"));
        SyncResultVO vo = service.apply(msg("Student", "20210001", "TAKES", "C:1001"), "KAFKA");
        assertEquals(1, vo.getWritten());
        assertEquals(1, vo.getEdgesWritten());
        assertEquals(1, resultDao.syncLogCount());
        assertTrue(resultDao.syncLogs().get(0).contains("KAFKA"));
    }

    @Test
    @DisplayName("白名单：未知节点类型被拒绝（40001），不落图")
    void unknownNodeTypeRejected() {
        BizException e = assertThrows(BizException.class, () -> service.apply(msg("Hacker", "1"), "HTTP"));
        assertEquals(40001, e.getCode());
        assertEquals(0L, store.counts().get("nodes"));
    }

    @Test
    @DisplayName("白名单：未知关系类型被拒绝（40001），且失败也写审计")
    void unknownRelationRejected() {
        GraphSyncMessage m = msg("Student", "20210001", "DROP_TABLE", "C:1001");
        BizException e = assertThrows(BizException.class, () -> service.apply(m, "HTTP"));
        assertEquals(40001, e.getCode());
        assertEquals(1, resultDao.syncLogCount(), "失败也必须留审计");
        assertTrue(resultDao.syncLogs().get(0).contains("|false|"));
    }

    @Test
    @DisplayName("幂等：相同 eventId 重复投递只写一次")
    void duplicateEventIdIsIdempotent() {
        GraphSyncMessage m = msg("Student", "20210001");
        m.setEventId("evt-001");
        service.apply(m, "KAFKA");
        SyncResultVO second = service.apply(m, "KAFKA");
        assertEquals(0, second.getWritten(), "重复事件不应再次写入");
        assertEquals(1, resultDao.syncLogCount(), "重复事件不应重复审计");
    }

    @Test
    @DisplayName("边数上限：超过 max-edges-per-message 直接拒绝")
    void tooManyEdgesRejected() {
        GraphProperties props = new GraphProperties();
        props.getSync().setMaxEdgesPerMessage(2);
        GraphSyncService limited = new GraphSyncService(store, resultDao, props);
        String[] pairs = new String[]{"TAKES", "C:1001", "TAKES", "C:1002", "TAKES", "C:1003"};
        BizException e = assertThrows(BizException.class,
                () -> limited.apply(msg("Student", "20210001", pairs), "HTTP"));
        assertEquals(40001, e.getCode());
    }

    @Test
    @DisplayName("DELETE：删除节点返回 written=1")
    void deleteNode() {
        store.upsertNode(NodeType.STUDENT, "20210009", Map.of("name", "待删"));
        GraphSyncMessage m = new GraphSyncMessage();
        m.setOp("DELETE");
        m.setNodeType("Student");
        m.setNodeId("20210009");
        SyncResultVO vo = service.apply(m, "HTTP");
        assertEquals(1, vo.getWritten());
        assertEquals(0L, store.counts().get("nodes"));
    }
}

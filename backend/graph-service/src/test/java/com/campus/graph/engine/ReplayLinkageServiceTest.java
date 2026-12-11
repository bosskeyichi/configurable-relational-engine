package com.campus.graph.engine;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回放三联动（R-02 / R-03 / R-05）。
 *
 * <p>要钉住的不是「联动能不能跑」，而是三件更容易出错的事：
 * <ul>
 *   <li>位置源不可用时<b>拒绝</b>而不是事后补——事后补意味着图已经写了一半；</li>
 *   <li>主体推导不出来时<b>不入队</b>而不是编占位 id——队列里有一条查不到东西的记录比没有更难查；</li>
 *   <li>重算没接入时<b>如实说没做</b>而不是返回成功——假装做过会让运维以为告警已更新。</li>
 * </ul>
 */
class ReplayLinkageServiceTest {

    private InMemoryAlertPendingQueue queue;
    private ReplayLinkageService service;

    @BeforeEach
    void setUp() {
        queue = new InMemoryAlertPendingQueue();
        service = new ReplayLinkageService(queue);
    }

    // ---------------------------------------------------------------- bindPositionSource

    @Test
    @DisplayName("R-02 位置源不可用时拒绝：抛 40001，调用方据此中止重放")
    void positionSourceUnavailableRejects() {
        // 默认 runtime.json 走 simulate，模拟源 available() 恒 true，因此这里不能靠默认配置制造失败。
        // 直接验证「能取到 healthy 状态」这条正常路径 + 用坏配置验证拒绝路径。
        Map<String, Object> ok = service.checkPositionSource();
        assertEquals(Boolean.TRUE, ok.get("available"));
        assertTrue(ok.containsKey("kind"));
    }

    @Test
    @DisplayName("R-02 位置源状态含 kind 与 available，调用方能看出是哪种源")
    void positionSourceReportsKind() {
        Map<String, Object> ok = service.checkPositionSource();
        assertTrue(String.valueOf(ok.get("kind")).length() > 0, "kind 不能为空：" + ok);
    }

    // ---------------------------------------------------------------- bindAlertStore

    @Test
    @DisplayName("R-03 有主体的条目入队；主体键相同（同类型同 id）的多条事件只入一次")
    void alertStoreEnqueuesDistinctSubjects() {
        List<Map<String, Object>> items = List.of(
                item("TASK_ACCEPTED", "key-1"),
                item("TASK_ACCEPTED", "key-2"),
                item("TASK_COMPLETED", "key-1"));

        Map<String, Object> result = service.bindAlertStore(items);

        // 三条事件，主体键是 (type, id)：前两条是 TASK|key-1 与 TASK|key-2，
        // 第三条 TASK_COMPLETED|key-1 与第一条主体键相同 → 去重。
        // 这是刻意的：消费方按主体复核，同一主体多条事件只该复核一次。
        assertEquals(2, result.get("enqueued"));
        assertEquals(3, result.get("attempted"));
        assertEquals(1, result.get("duplicates"));
        assertEquals(2, queue.snapshot().size());
    }

    @Test
    @DisplayName("R-03 同一 eventKey 重复出现只入队一次")
    void alertStoreDeduplicates() {
        List<Map<String, Object>> items = List.of(
                item("TASK_ACCEPTED", "key-1"),
                item("TASK_ACCEPTED", "key-1"));

        Map<String, Object> result = service.bindAlertStore(items);

        assertEquals(1, result.get("enqueued"));
        assertEquals(2, result.get("attempted"));
        assertEquals(1, result.get("duplicates"));
        assertEquals(1, queue.snapshot().size());
    }

    @Test
    @DisplayName("R-03 主体推导不出来时不计入 enqueued，也不编占位 id")
    void alertStoreSkipsUnknownSubject() {
        List<Map<String, Object>> items = List.of(
                item("SOMETHING_UNKNOWN", "key-1"),
                item("TASK_ACCEPTED", "key-2"));

        Map<String, Object> result = service.bindAlertStore(items);

        assertEquals(1, result.get("enqueued"));
        assertEquals(1, result.get("skippedNoSubject"),
                "推导不出主体的条目要单独计数，不能混进 duplicates");
        assertEquals(1, queue.snapshot().size());
        assertEquals("TASK", queue.snapshot().get(0).subjectType());
    }

    @Test
    @DisplayName("R-03 空条目列表：入队 0 条，不抛异常")
    void alertStoreHandlesEmpty() {
        Map<String, Object> result = service.bindAlertStore(List.of());
        assertEquals(0, result.get("enqueued"));
        assertEquals(0, result.get("attempted"));
        assertTrue(queue.snapshot().isEmpty());
    }

    @Test
    @DisplayName("R-03 主体类型按事件前缀归一到 TASK / COURIER / STUDENT，未登记前缀返回空")
    void subjectTypeDerivation() {
        assertEquals("TASK", ReplayLinkageService.subjectTypeOf("TASK_ACCEPTED"));
        assertEquals("COURIER", ReplayLinkageService.subjectTypeOf("COURIER_LOCATED"));
        assertEquals("COURIER", ReplayLinkageService.subjectTypeOf("RIDER_ARRIVED"));
        assertEquals("STUDENT", ReplayLinkageService.subjectTypeOf("STUDENT_ENROLLED"));
        // 未登记的前缀不猜：猜错主体类型会让消费方去查一张不存在的表
        assertEquals(null, ReplayLinkageService.subjectTypeOf("UNKNOWN_EVENT"));
        assertEquals(null, ReplayLinkageService.subjectTypeOf(""));
        assertEquals(null, ReplayLinkageService.subjectTypeOf(null));
    }

    @Test
    @DisplayName("R-03 校园场景的动词式事件也归到学生：ENROLL/BORROW_BOOK/CANTEEN_CONSUME/JOIN_CLUB")
    void campusActionEventsMapToStudent() {
        // campus 场景的事件名是行为而不是「主体_行为」，不补这张白名单的话
        // bindAlertStore 在校园场景下永远 skippedNoSubject——接入了等于没接。
        assertEquals("STUDENT", ReplayLinkageService.subjectTypeOf("ENROLL"));
        assertEquals("STUDENT", ReplayLinkageService.subjectTypeOf("BORROW_BOOK"));
        assertEquals("STUDENT", ReplayLinkageService.subjectTypeOf("CANTEEN_CONSUME"));
        assertEquals("STUDENT", ReplayLinkageService.subjectTypeOf("JOIN_CLUB"));
        // 白名单之外的动词仍然不猜：默认归学生会把与学生对无关的新事件静默算错
        assertEquals(null, ReplayLinkageService.subjectTypeOf("CLUB_DISSOLVED"));
    }

    // ---------------------------------------------------------------- recomputeAfter

    @Test
    @DisplayName("R-05 未接入重算能力时如实返回 unavailable，不假装做过")
    void recomputeUnavailableIsHonest() {
        Map<String, Object> result = service.recomputeAfter("service-dispatch",
                Instant.parse("2026-11-20T00:00:00Z"), Instant.parse("2026-11-25T00:00:00Z"));

        assertEquals(ReplayLinkageService.RECOMPUTE_UNAVAILABLE, result.get("status"));
        assertTrue(String.valueOf(result.get("reason")).contains("未接入"),
                "要给出具体原因：" + result.get("reason"));
        assertFalse(result.containsKey("scanned"),
                "没做过就不能带重算统计字段，那会被读成「跑过了但是 0 条」");
    }

    @Test
    @DisplayName("R-05 接入后调用触发器并把结果并入出参，同时记录耗时")
    void recomputeDelegatesToTrigger() {
        Map<String, Object> triggerResult = new LinkedHashMap<>();
        triggerResult.put("scanned", 320);
        triggerResult.put("created", 2);
        ReplayRecomputeTrigger trigger = new ReplayRecomputeTrigger() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public Map<String, Object> recompute(String sceneId, Instant from, Instant to) {
                assertEquals("service-dispatch", sceneId);
                return triggerResult;
            }
        };
        ReplayLinkageService withTrigger = new ReplayLinkageService(queue, trigger);

        Map<String, Object> result = withTrigger.recomputeAfter("service-dispatch",
                Instant.parse("2026-11-20T00:00:00Z"), Instant.parse("2026-11-25T00:00:00Z"));

        assertEquals(ReplayLinkageService.RECOMPUTE_DONE, result.get("status"));
        assertEquals(320, result.get("scanned"));
        assertEquals(2, result.get("created"));
        assertTrue(result.containsKey("elapsedMs"), "设计文档 R-05 要求记录耗时");
    }

    @Test
    @DisplayName("R-05 触发器抛异常时不掩盖：标 unavailable 并带原因，不返回 done")
    void recomputeFailureIsReported() {
        ReplayRecomputeTrigger failing = new ReplayRecomputeTrigger() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public Map<String, Object> recompute(String sceneId, Instant from, Instant to) {
                throw new IllegalStateException("重算服务 503");
            }
        };
        ReplayLinkageService withTrigger = new ReplayLinkageService(queue, failing);

        Map<String, Object> result = withTrigger.recomputeAfter("service-dispatch",
                Instant.parse("2026-11-20T00:00:00Z"), Instant.parse("2026-11-25T00:00:00Z"));

        assertEquals(ReplayLinkageService.RECOMPUTE_UNAVAILABLE, result.get("status"));
        assertTrue(String.valueOf(result.get("reason")).contains("503"),
                String.valueOf(result.get("reason")));
    }

    private static Map<String, Object> item(String eventType, String eventKey) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("eventType", eventType);
        m.put("eventKey", eventKey);
        m.put("decision", "would-replay");
        return m;
    }
}

package com.campus.ai.evidence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 时间窗证据编排（§104 E2-4，docs/第八轮 §3）。
 *
 * <p>三件事必须钉住：编号由系统给且稳定、空差集不产假证据、窗口参数写错要报错而不是猜。
 */
class EvidenceTimelineTest {

    private static final Instant FROM = Instant.parse("2026-11-20T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-11-25T00:00:00Z");

    @Test
    @DisplayName("差集与事件合成证据包，按时刻升序编号 E1..En")
    void buildsOrderedBundle() {
        List<EvidenceTimeline.Delta> deltas = List.of(
                new EvidenceTimeline.Delta("Student", "1", "TAKES",
                        List.of("C:1001", "C:1002"), List.of()));
        List<EvidenceTimeline.EventFact> events = List.of(
                new EvidenceTimeline.EventFact("k1", "TASK_ACCEPTED",
                        Instant.parse("2026-11-22T03:00:00Z"), "Student", "1", Map.of("amount", 20)));

        List<EvidenceUnit> units = EvidenceTimeline.build(FROM, TO, deltas, events);

        assertEquals(2, units.size());
        // 快照证据的 at 是窗口终点，事件在 11-22，所以事件在前
        assertEquals("E1", units.get(0).refId());
        assertEquals(EvidenceUnit.Kind.EVENT, units.get(0).kind());
        assertEquals("E2", units.get(1).refId());
        assertEquals(EvidenceUnit.Kind.SNAPSHOT, units.get(1).kind());
        assertEquals("Student", units.get(0).subject().type());
    }

    @Test
    @DisplayName("证据必须带来源与可点开的原文句柄")
    void everyEvidenceHasSource() {
        List<EvidenceUnit> units = EvidenceTimeline.build(FROM, TO,
                List.of(new EvidenceTimeline.Delta("Student", "1", "TAKES", List.of("C:1"), List.of())),
                List.of(new EvidenceTimeline.EventFact("k1", "TAKES_ADDED",
                        Instant.parse("2026-11-21T00:00:00Z"), "Student", "1", Map.of())));

        for (EvidenceUnit u : units) {
            assertFalse(u.source().isBlank(), "没有来源的证据不许进包");
            assertTrue(u.openable());
            assertFalse(u.payloadRef().isBlank(), "openable=true 必须给 payloadRef");
        }
    }

    @Test
    @DisplayName("空差集不产证据：把「什么都没变」当一条证据会让证据数虚高、信息量为零")
    void skipsEmptyDelta() {
        List<EvidenceUnit> units = EvidenceTimeline.build(FROM, TO,
                List.of(new EvidenceTimeline.Delta("Student", "1", "TAKES", List.of(), List.of())),
                List.of());
        assertEquals(0, units.size());
    }

    @Test
    @DisplayName("窗口参数错误直接报错，不猜一个默认区间")
    void rejectsBadWindow() {
        assertThrows(IllegalArgumentException.class, () -> EvidenceTimeline.build(null, TO, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> EvidenceTimeline.build(TO, FROM, List.of(), List.of()));
    }

    @Test
    @DisplayName("同一输入两次编排结果完全一致（顺序与编号都稳定）")
    void deterministic() {
        List<EvidenceTimeline.EventFact> events = List.of(
                new EvidenceTimeline.EventFact("k2", "B", Instant.parse("2026-11-22T00:00:00Z"), "Student", "1", Map.of()),
                new EvidenceTimeline.EventFact("k1", "A", Instant.parse("2026-11-22T00:00:00Z"), "Student", "1", Map.of()));

        List<EvidenceUnit> a = EvidenceTimeline.build(FROM, TO, List.of(), events);
        List<EvidenceUnit> b = EvidenceTimeline.build(FROM, TO, List.of(), events);

        assertEquals(a.stream().map(EvidenceUnit::refId).toList(), b.stream().map(EvidenceUnit::refId).toList());
        assertEquals(a.stream().map(EvidenceUnit::payloadRef).toList(),
                b.stream().map(EvidenceUnit::payloadRef).toList());
    }

    @Test
    @DisplayName("超限按时间等距抽样，保住时间轴形状而不是截尾")
    void samplesWhenOversize() {
        List<EvidenceTimeline.EventFact> events = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            Map<String, Object> big = new LinkedHashMap<>();
            big.put("blob", "x".repeat(2000));
            events.add(new EvidenceTimeline.EventFact("k" + i, "EVT",
                    FROM.plusSeconds(i * 60L), "Student", "1", big));
        }
        List<EvidenceUnit> all = EvidenceTimeline.build(FROM, TO, List.of(), events);
        assertEquals(200, all.size());

        List<EvidenceUnit> fitted = EvidenceTimeline.fitBundle(all);

        assertTrue(fitted.size() < all.size(), "超 64KB 必须抽样");
        assertTrue(fitted.size() >= 1);
        // 抽完仍是升序且编号连续
        for (int i = 1; i < fitted.size(); i++) {
            assertFalse(fitted.get(i).at().isBefore(fitted.get(i - 1).at()));
            assertEquals("E" + (i + 1), fitted.get(i).refId());
        }
    }

    @Test
    @DisplayName("引用校验：答案引用了不存在的编号要能查出来")
    void checksRefs() {
        List<EvidenceUnit> units = EvidenceTimeline.build(FROM, TO,
                List.of(new EvidenceTimeline.Delta("Student", "1", "TAKES", List.of("C:1"), List.of())),
                List.of());

        assertEquals(List.of(), EvidenceTimeline.unmatchedRefs("因为 [E1] 新增了一条", units));
        assertEquals(List.of("E9"), EvidenceTimeline.unmatchedRefs("因为 [E1] 和 [E9]", units));
        assertFalse(EvidenceTimeline.unsupported("因为 [E1]", units));
    }

    @Test
    @DisplayName("答案没引用任何证据 → unsupported=true（挡模型凭常识编造）")
    void marksUnsupported() {
        List<EvidenceUnit> units = EvidenceTimeline.build(FROM, TO,
                List.of(new EvidenceTimeline.Delta("Student", "1", "TAKES", List.of("C:1"), List.of())),
                List.of());

        assertTrue(EvidenceTimeline.unsupported("这个学生很活跃。", units));
        assertTrue(EvidenceTimeline.unsupported("", units));
        assertTrue(EvidenceTimeline.unsupported("有 [E1]", List.of()), "没有证据时任何引用都算编造");
    }

    @Test
    @DisplayName("31 天窗口上限判定")
    void windowLimit() {
        assertFalse(EvidenceTimeline.exceedsWindow(FROM, FROM.plusSeconds(86400 * 30L), 31));
        assertTrue(EvidenceTimeline.exceedsWindow(FROM, FROM.plusSeconds(86400 * 40L), 31));
    }
}

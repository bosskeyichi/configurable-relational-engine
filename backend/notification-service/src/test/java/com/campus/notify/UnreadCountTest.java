package com.campus.notify;

import com.campus.notify.domain.UnreadCount;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 未读计数的纯逻辑测试。
 *
 * <p>重点验证"下限不为负"：重复标记已读、或 Redis 与 DB 短暂不一致时，
 * 计数被打成负数会让前端显示 -1 个红点，比计数偏多更难解释。
 */
class UnreadCountTest {

    @Test
    @DisplayName("构造时 total 等于三个分项之和")
    void totalIsSumOfTypes() {
        UnreadCount c = new UnreadCount(2, 3, 0);
        assertEquals(5, c.getTotal());
    }

    @Test
    @DisplayName("increment 按类型分别累加，total 同步")
    void incrementByType() {
        UnreadCount c = new UnreadCount(0, 0, 0);
        c.increment("WARNING");
        c.increment("NOTICE");
        c.increment("NOTICE");
        c.increment("SYSTEM");
        assertEquals(1, c.getWarning());
        assertEquals(2, c.getNotice());
        assertEquals(1, c.getSystem());
        assertEquals(4, c.getTotal());
    }

    @Test
    @DisplayName("未知类型按 NOTICE 处理，不丢消息")
    void unknownTypeFallsBackToNotice() {
        UnreadCount c = new UnreadCount(0, 0, 0);
        c.increment("SOMETHING_NEW");
        assertEquals(1, c.getNotice());
        assertEquals(1, c.getTotal());
    }

    @Test
    @DisplayName("decrement 不会把任一分项或总数打成负数")
    void decrementNeverGoesNegative() {
        UnreadCount c = new UnreadCount(1, 1, 0);
        c.decrement("WARNING");
        c.decrement("WARNING");
        c.decrement("WARNING");
        assertEquals(0, c.getWarning());
        assertEquals(1, c.getTotal(), "总数只按实际扣减，不应变负");
    }
}

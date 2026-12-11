package com.campus.graph.engine;

import com.campus.graph.engine.SceneConfigLoader.PrivacyConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 差分隐私：拉普拉斯机制的正确性、预算记账、脱敏档位、个体边界。
 *
 * <p>要钉住的不是「有没有加随机数」，而是四件更容易出错的事：
 * <ul>
 *   <li><b>尺度公式</b>：噪声尺度必须等于 敏感度/epsilon，epsilon 越小噪声越大；</li>
 *   <li><b>可复现</b>：同种子同 key 结果一致，不同 key 互相独立；</li>
 *   <li><b>预算</b>：串行累加，耗尽后拒绝给数字而不是给一个没保证的数字；</li>
 *   <li><b>个体边界</b>：个体 key 必须被拒绝加噪，而不是"加一点点"。</li>
 * </ul>
 */
class DifferentialPrivacyTest {

    private static PrivacyConfig config(boolean enabled, double epsilon) {
        return new PrivacyConfig(enabled, epsilon, 1.0d, SensitiveMasker.MASK, 20261126L);
    }

    // ---------------------------------------------------------------- 尺度公式

    @Test
    @DisplayName("噪声尺度 = 敏感度 / epsilon；计数类敏感度恒为 1")
    void scaleEqualsSensitivityOverEpsilon() {
        assertEquals(1.0d, PrivacyGuard.enabled(1.0d, 1.0d, 1L).scale(), 1e-9);
        assertEquals(10.0d, PrivacyGuard.enabled(0.1d, 1.0d, 1L).scale(), 1e-9);
        // 敏感度不是 1 时也要成立（均值类统计的敏感度与计数不同）
        assertEquals(4.0d, PrivacyGuard.enabled(0.5d, 2.0d, 1L).scale(), 1e-9);
    }

    @Test
    @DisplayName("epsilon 越小噪声越大：用 500 次采样的平均绝对偏差验证")
    void smallerEpsilonMeansLargerNoise() {
        double meanAbsSmall = meanAbsDeviation(0.1d, 500);
        double meanAbsLarge = meanAbsDeviation(10.0d, 500);

        assertTrue(meanAbsSmall > meanAbsLarge * 10,
                "epsilon=0.1 的平均绝对偏差应显著大于 epsilon=10，实际 "
                        + meanAbsSmall + " vs " + meanAbsLarge);
        // 拉普拉斯分布的平均绝对偏差 = 尺度 b。epsilon=10 时 b=0.1，500 次采样应落在 0.05–0.2
        assertTrue(meanAbsLarge > 0.03d && meanAbsLarge < 0.3d,
                "epsilon=10 的偏差应接近 b=0.1，实际 " + meanAbsLarge);
    }

    @Test
    @DisplayName("关闭态原值返回，不加任何噪声（回归：改造前输出不变）")
    void disabledReturnsExactValue() {
        PrivacyGuard off = PrivacyGuard.of(false, 1.0d, 1.0d, 1L);
        assertEquals(42.0d, off.perturb(42.0d, "x"), 0d);
        assertEquals(42L, off.perturbCount(42L, "x"));
        assertEquals(0.5d, off.perturbRatio(0.5d, "x"), 0d);
    }

    @Test
    @DisplayName("计数加噪不产生负数：负数人数没有业务含义")
    void countNeverNegative() {
        PrivacyGuard guard = PrivacyGuard.enabled(0.01d, 1.0d, 7L);
        for (int i = 0; i < 200; i++) {
            assertTrue(guard.perturbCount(0L, "k" + i) >= 0L);
        }
    }

    @Test
    @DisplayName("比例加噪裁剪到 [0,1]：越界会让前端进度条画出负数")
    void ratioClamped() {
        PrivacyGuard guard = PrivacyGuard.enabled(0.01d, 1.0d, 7L);
        for (int i = 0; i < 200; i++) {
            double v = guard.perturbRatio(0.5d, "r" + i);
            assertTrue(v >= 0d && v <= 1d, "越界：" + v);
        }
    }

    // ---------------------------------------------------------------- 可复现

    @Test
    @DisplayName("同种子同 key 结果完全一致；不同 key 互不相关")
    void reproducibleWithSameSeed() {
        PrivacyGuard a = PrivacyGuard.enabled(1.0d, 1.0d, 20261126L);
        PrivacyGuard b = PrivacyGuard.enabled(1.0d, 1.0d, 20261126L);

        assertEquals(a.perturb(100d, "overview"), b.perturb(100d, "overview"), 0d,
                "同种子同 key 必须逐位一致，否则演示与单测都不可复现");

        // 不同 key 的噪声应不同：若相同说明种子派生没起作用，同一批统计的噪声会同向偏移
        double n1 = a.perturb(100d, "overview") - 100d;
        double n2 = a.perturb(100d, "warningStats") - 100d;
        assertTrue(Math.abs(n1 - n2) > 1e-12, "不同 key 的噪声不该完全相同");
    }

    @Test
    @DisplayName("不同种子产生不同噪声")
    void differentSeedDifferentNoise() {
        PrivacyGuard a = PrivacyGuard.enabled(1.0d, 1.0d, 1L);
        PrivacyGuard b = PrivacyGuard.enabled(1.0d, 1.0d, 2L);
        assertTrue(Math.abs(a.perturb(100d, "k") - b.perturb(100d, "k")) > 1e-12);
    }

    // ---------------------------------------------------------------- 预算

    @Test
    @DisplayName("预算串行累加：每次消耗累加，超上限后拒绝")
    void budgetAccumulatesAndRejects() {
        PrivacyBudget budget = new PrivacyBudget(2.5d);

        assertTrue(budget.tryConsume("overview", 1.0d).granted());
        assertTrue(budget.tryConsume("overview", 1.0d).granted());
        assertEquals(2.0d, budget.spent("overview"), 1e-9);

        PrivacyBudget.Grant third = budget.tryConsume("overview", 1.0d);
        assertFalse(third.granted(), "2.0 + 1.0 超过 2.5，必须拒绝");
        assertNotNull(third.reason());
        assertTrue(third.reason().contains("耗尽"), third.reason());
        // 被拒绝的申请不能扣额度：否则重试几次就把剩余额度吃光
        assertEquals(2.0d, budget.spent("overview"), 1e-9);
    }

    @Test
    @DisplayName("按 key 分段记账：一个统计项耗尽不影响另一个")
    void budgetIsPerKey() {
        PrivacyBudget budget = new PrivacyBudget(1.0d);
        assertTrue(budget.tryConsume("overview", 1.0d).granted());
        assertFalse(budget.tryConsume("overview", 1.0d).granted());
        assertTrue(budget.tryConsume("deptStats", 1.0d).granted(),
                "不同统计项是不同数据集上的查询，各有一份预算");
    }

    @Test
    @DisplayName("预算耗尽后 ScenePrivacy 返回 null，而不是给一个没有 DP 保证的数字")
    void exhaustedBudgetYieldsNull() {
        ScenePrivacy privacy = ScenePrivacy.fromLevel(config(true, 1.0d), PrivacyLevel.BASIC, 1.0d);

        assertNotNull(privacy.perturbAggregate("overview:nodes", 100d),
                "第一次应批准");
        assertNull(privacy.perturbAggregate("overview:nodes", 100d),
                "预算耗尽必须返回 null——给一个看起来正常的数字会让调用方以为它仍有 DP 保证");
    }

    @Test
    @DisplayName("预算耗尽后统计接口如实标 budgetExhausted，不给数字")
    void overviewMarksBudgetExhausted() {
        ScenePrivacy privacy = ScenePrivacy.fromLevel(config(true, 1.0d), PrivacyLevel.BASIC, 1.0d);
        com.campus.graph.dao.InMemoryGraphStore store = new com.campus.graph.dao.InMemoryGraphStore();
        com.campus.graph.domain.GraphTypeRef type =
                com.campus.graph.domain.GraphTypeCatalog.ofEnums().byLabel("STUDENT").orElseThrow();
        store.upsertNode(type, "1", new java.util.LinkedHashMap<>());

        com.campus.graph.service.GraphQueryService svc = new com.campus.graph.service.GraphQueryService(
                store, new com.campus.graph.service.G6Formatter(),
                new com.campus.graph.config.GraphProperties(), null, privacy);

        assertEquals(1.0d, privacy.budget().total(), 1e-9,
                "构造时传入的总预算必须生效");
        Map<String, Object> first = svc.overview();
        assertNotNull(first.get("nodeCount"), "第一次应给数字：" + first);
        assertEquals(1.0d, privacy.budget().spent("overview"), 1e-9,
                "一次 overview 应扣一次预算（不是按字段扣两次）");

        Map<String, Object> second = svc.overview();
        assertNull(second.get("nodeCount"), "预算耗尽后不给数字：" + second);
        assertEquals(Boolean.TRUE, second.get("budgetExhausted"));
        assertNotNull(second.get("budgetNote"));
        // ready 仍用真值：预算耗尽不能让有数据的库被报成空库
        assertEquals(Boolean.TRUE, second.get("ready"));
    }

    // ---------------------------------------------------------------- 个体边界

    @Test
    @DisplayName("个体 key 被拒绝加噪：差分隐私只保护聚合统计")
    void individualKeysRejected() {
        ScenePrivacy privacy = ScenePrivacy.fromLevel(config(true, 1.0d), PrivacyLevel.BASIC, 10d);

        for (String key : List.of("student:20210001", "portrait:20210001",
                "worker:WK:3001", "user:1", "individual:1")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> privacy.perturbAggregate(key, 1.0d),
                    "key " + key + " 必须被拒绝");
            assertTrue(e.getMessage().contains("个体"), e.getMessage());
        }
    }

    @Test
    @DisplayName("聚合 key 正常放行；空 key 被拒（预算记账与噪声派生都要用它）")
    void aggregateKeysAllowed() {
        ScenePrivacy privacy = ScenePrivacy.fromLevel(config(true, 1.0d), PrivacyLevel.BASIC, 10d);
        assertNotNull(privacy.perturbAggregate("overview:nodes", 100d));
        assertNotNull(privacy.perturbAggregate("deptDistribution:CS", 50d));
        assertThrows(IllegalArgumentException.class, () -> privacy.perturbAggregate(null, 1d));
    }

    @Test
    @DisplayName("describe() 显式声明个体画像不加噪，让这条边界可被运维看到")
    void describeDeclaresIndividualBoundary() {
        ScenePrivacy privacy = ScenePrivacy.fromLevel(config(true, 1.0d), PrivacyLevel.STRICT, 10d);
        Map<String, Object> d = privacy.describe();

        assertEquals("strict", d.get("level"));
        assertEquals("disabled", d.get("individualPerturbation"));
        assertTrue(String.valueOf(d.get("individualNote")).contains("个体画像"));
        assertNotNull(d.get("budget"));
    }

    // ---------------------------------------------------------------- 档位

    @Test
    @DisplayName("三档的 epsilon 与脱敏动作按设计固定：basic=1.0/mask，strict=0.1/hash")
    void levelParameters() {
        assertEquals(1.0d, PrivacyLevel.BASIC.epsilon(), 0d);
        assertEquals(SensitiveMasker.MASK, PrivacyLevel.BASIC.maskAction());
        assertEquals(0.1d, PrivacyLevel.STRICT.epsilon(), 0d);
        assertEquals(SensitiveMasker.HASH, PrivacyLevel.STRICT.maskAction());
        assertFalse(PrivacyLevel.NONE.perturbEnabled());
        assertTrue(PrivacyLevel.BASIC.perturbEnabled());
        assertTrue(PrivacyLevel.STRICT.perturbEnabled());
    }

    @Test
    @DisplayName("档位解析：未知值回落 none，不回落 strict（否则配置写错会让整站统计变噪声）")
    void levelParseFallsBackToNone() {
        assertEquals(PrivacyLevel.NONE, PrivacyLevel.parse(null));
        assertEquals(PrivacyLevel.NONE, PrivacyLevel.parse(""));
        assertEquals(PrivacyLevel.NONE, PrivacyLevel.parse("unknown"));
        assertEquals(PrivacyLevel.BASIC, PrivacyLevel.parse("BASIC"));
        assertEquals(PrivacyLevel.STRICT, PrivacyLevel.parse(" Strict "));
    }

    @Test
    @DisplayName("strict 档的噪声显著大于 basic 档（同一 key、同一种子）")
    void strictNoisierThanBasic() {
        PrivacyConfig base = config(false, 1.0d);
        ScenePrivacy basic = ScenePrivacy.fromLevel(base, PrivacyLevel.BASIC, 100d);
        ScenePrivacy strict = ScenePrivacy.fromLevel(base, PrivacyLevel.STRICT, 100d);

        double basicDev = Math.abs(basic.perturbAggregate("k", 1000d) - 1000d);
        double strictDev = Math.abs(strict.perturbAggregate("k", 1000d) - 1000d);

        assertTrue(strictDev > basicDev,
                "strict 的偏差应更大，实际 basic=" + basicDev + " strict=" + strictDev);
    }

    @Test
    @DisplayName("none 档不加噪，输出与真值逐位一致（改造前行为）")
    void noneLevelIsExact() {
        ScenePrivacy privacy = ScenePrivacy.fromLevel(config(true, 1.0d), PrivacyLevel.NONE, 10d);
        assertEquals(100.0d, privacy.perturbAggregate("k", 100.0d), 0d);
        assertEquals(100L, privacy.perturbAggregateCount("k", 100L));
    }

    // ---------------------------------------------------------------- 辅助

    private static double meanAbsDeviation(double epsilon, int samples) {
        PrivacyGuard guard = PrivacyGuard.enabled(epsilon, 1.0d, 20261126L);
        double sum = 0d;
        for (int i = 0; i < samples; i++) {
            sum += Math.abs(guard.perturb(0d, "sample-" + i));
        }
        return sum / samples;
    }
}

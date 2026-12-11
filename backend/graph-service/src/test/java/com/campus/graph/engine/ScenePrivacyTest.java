package com.campus.graph.engine;

import com.campus.graph.engine.SceneConfigLoader.PrivacyConfig;
import com.campus.graph.engine.SceneConfigLoader.RuntimeConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 轻量隐私计算单测：统计扰动、字段脱敏、数据分级、运行时配置解析。
 *
 * <p>断言口径说明：噪声是随机的，不做"等于某个值"的断言，
 * 只断言区间、可复现性、随 epsilon 单调变化这些不依赖具体取值的性质。
 * 写死具体噪声值的测试会在换种子后整片失败，且证明不了任何东西。
 */
class ScenePrivacyTest {

    private static Path engineRoot() {
        Path p = Path.of("config/engine");
        if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
            return p.toAbsolutePath();
        }
        p = Path.of("..", "config", "engine");
        if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
            return p.toAbsolutePath();
        }
        return Path.of("..", "..", "config", "engine").toAbsolutePath();
    }

    // ---------- 扰动：默认关闭 ----------

    @Test
    @DisplayName("关闭态原样返回：默认配置不改变任何输出")
    void disabledKeepsValues() {
        PrivacyGuard guard = PrivacyGuard.DISABLED;
        assertFalse(guard.enabled());
        assertEquals(1234.0d, guard.perturb(1234.0d, "nodeCount"), 1e-12);
        assertEquals(42L, guard.perturbCount(42L, "edgeCount"));
        assertEquals(0.42d, guard.perturbRatio(0.42d, "onTimeRate"), 1e-12);
        assertFalse(ScenePrivacy.disabled().perturbEnabled());
    }

    @Test
    @DisplayName("关闭态批量计数不改动，也不换返回类型")
    void disabledKeepsMapIdentity() {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("nodeCount", 7L);
        counts.put("edgeCount", 9L);
        assertTrue(PrivacyGuard.DISABLED.perturbCounts(counts) == counts);
        assertEquals(7L, counts.get("nodeCount"));
    }

    // ---------- 扰动：开启后的性质 ----------

    @Test
    @DisplayName("开启后同一 key 同一种子可复现，不同 key 噪声不同")
    void noiseIsReproduciblePerKey() {
        PrivacyGuard a = PrivacyGuard.enabled(1.0d, 1.0d, 20261126L);
        PrivacyGuard b = PrivacyGuard.enabled(1.0d, 1.0d, 20261126L);
        assertEquals(a.perturb(100d, "nodeCount"), b.perturb(100d, "nodeCount"), 1e-12);
        // 同一个 key 重复取值必须一致，否则同一次查询的列表里会出现前后不一致的数字
        assertEquals(a.perturb(100d, "nodeCount"), a.perturb(100d, "nodeCount"), 1e-12);
        assertNotEquals(a.perturb(100d, "nodeCount"), a.perturb(100d, "edgeCount"));
    }

    @Test
    @DisplayName("换种子结果不同：种子变了不能还出同一串噪声")
    void seedChangesNoise() {
        PrivacyGuard a = PrivacyGuard.enabled(1.0d, 1.0d, 1L);
        PrivacyGuard b = PrivacyGuard.enabled(1.0d, 1.0d, 2L);
        assertNotEquals(a.perturb(100d, "nodeCount"), b.perturb(100d, "nodeCount"));
    }

    @Test
    @DisplayName("epsilon 越小噪声越大：尺度与 epsilon 成反比")
    void smallerEpsilonMeansLargerNoise() {
        assertEquals(2.0d, PrivacyGuard.enabled(0.5d, 1.0d, 1L).scale(), 1e-12);
        assertEquals(10.0d, PrivacyGuard.enabled(0.1d, 1.0d, 1L).scale(), 1e-12);
        // 用同一组 key 的噪声绝对值均值比较，避免单点偶然
        double strong = meanAbsNoise(0.1d);
        double weak = meanAbsNoise(10.0d);
        assertTrue(strong > weak * 5, "epsilon=0.1 的噪声应显著大于 epsilon=10: " + strong + " vs " + weak);
    }

    private static double meanAbsNoise(double epsilon) {
        PrivacyGuard guard = PrivacyGuard.enabled(epsilon, 1.0d, 20261126L);
        double sum = 0d;
        int n = 40;
        for (int i = 0; i < n; i++) {
            sum += Math.abs(guard.perturb(0d, "k" + i));
        }
        return sum / n;
    }

    @Test
    @DisplayName("计数扰动不为负：负数人数没有业务含义")
    void countNeverNegative() {
        PrivacyGuard guard = PrivacyGuard.enabled(0.01d, 1.0d, 20261126L);
        for (int i = 0; i < 50; i++) {
            assertTrue(guard.perturbCount(0L, "k" + i) >= 0L);
            assertTrue(guard.perturbCount(1L, "k" + i) >= 0L);
        }
    }

    @Test
    @DisplayName("比例扰动裁剪到 0 到 1，不画出负数进度条")
    void ratioStaysInRange() {
        PrivacyGuard guard = PrivacyGuard.enabled(0.01d, 1.0d, 20261126L);
        for (int i = 0; i < 50; i++) {
            double low = guard.perturbRatio(0d, "k" + i);
            double high = guard.perturbRatio(1d, "h" + i);
            assertTrue(low >= 0d && low <= 1d);
            assertTrue(high >= 0d && high <= 1d);
        }
    }

    @Test
    @DisplayName("批量计数保留全部键，顺序不参与噪声计算")
    void batchCountsKeepsKeys() {
        PrivacyGuard guard = PrivacyGuard.enabled(1.0d, 1.0d, 20261126L);
        Map<String, Long> a = new LinkedHashMap<>();
        a.put("nodeCount", 100L);
        a.put("edgeCount", 200L);
        Map<String, Long> b = new LinkedHashMap<>();
        b.put("edgeCount", 200L);
        b.put("nodeCount", 100L);
        Map<String, Long> outA = guard.perturbCounts(a);
        Map<String, Long> outB = guard.perturbCounts(b);
        assertEquals(2, outA.size());
        assertEquals(outA.get("nodeCount"), outB.get("nodeCount"));
        assertEquals(outA.get("edgeCount"), outB.get("edgeCount"));
    }

    @Test
    @DisplayName("参数非法直接拒绝：epsilon 与 sensitivity 必须为正")
    void rejectsBadParameters() {
        assertThrows(IllegalArgumentException.class, () -> PrivacyGuard.enabled(0d, 1.0d, 1L));
        assertThrows(IllegalArgumentException.class, () -> PrivacyGuard.enabled(-1d, 1.0d, 1L));
        assertThrows(IllegalArgumentException.class, () -> PrivacyGuard.enabled(1d, 0d, 1L));
        assertThrows(IllegalArgumentException.class,
                () -> PrivacyGuard.enabled(Double.POSITIVE_INFINITY, 1.0d, 1L));
        // 关闭态也要校验，免得打开开关那天才发现配置是坏的
        assertThrows(IllegalArgumentException.class, () -> PrivacyGuard.of(false, 0d, 1.0d, 1L));
    }

    // ---------- 脱敏 ----------

    @Test
    @DisplayName("手机号与邮箱按固定规则脱敏")
    void maskPhoneAndEmail() {
        assertEquals("138****1234", SensitiveMasker.maskPhone("13800001234"));
        assertEquals("z***@edu.cn", SensitiveMasker.maskEmail("zhangsan@edu.cn"));
        // 位数不足按通用规则，不硬凑成手机号样式
        assertEquals("1****9", SensitiveMasker.maskPhone("123456789"));
        // 不是邮箱格式时不能原样返回，按通用掩码保留首尾
        assertEquals("a****f", SensitiveMasker.maskEmail("abcdef"));
    }

    @Test
    @DisplayName("姓名与证件号脱敏保留必要区分度")
    void maskNameAndId() {
        assertEquals("张*", SensitiveMasker.maskName("张三"));
        assertEquals("张*三", SensitiveMasker.maskName("张小三"));
        assertEquals("*", SensitiveMasker.maskName("张"));
        assertEquals("1101**********34", SensitiveMasker.maskIdCard("110101199003071234"));
    }

    @Test
    @DisplayName("坐标模糊到街区级，不按小数位截断")
    void maskCoordinate() {
        assertEquals(116.4d, SensitiveMasker.maskCoordinate(116.3975d), 1e-9);
        assertEquals(39.91d, SensitiveMasker.maskCoordinate(39.9087d), 1e-9);
    }

    @Test
    @DisplayName("通用掩码长度不随原文变化，避免长度本身泄漏信息")
    void genericMaskHidesLength() {
        assertEquals("a****z", SensitiveMasker.mask("abcdefghijklmnopqrstuvwxyz"));
        assertEquals("a****z", SensitiveMasker.mask("abz"));
        assertEquals("*", SensitiveMasker.mask("a"));
        assertEquals("a*", SensitiveMasker.mask("ab"));
    }

    @Test
    @DisplayName("哈希稳定且不可逆，同一输入多次调用结果一致")
    void hashIsStable() {
        String h1 = SensitiveMasker.hash("20210001");
        String h2 = SensitiveMasker.hash("20210001");
        assertEquals(h1, h2);
        assertEquals(16, h1.length());
        assertNotEquals(h1, SensitiveMasker.hash("20210002"));
        assertFalse(h1.contains("20210001"));
    }

    @Test
    @DisplayName("聚合把精确值压到量级，非数字退回掩码")
    void aggregateRoundsToMagnitude() {
        assertEquals("7.0", SensitiveMasker.aggregate("6.8"));
        assertEquals("20.0", SensitiveMasker.aggregate("21.5"));
        assertEquals("200.0", SensitiveMasker.aggregate("215.0"));
        assertEquals("2000.0", SensitiveMasker.aggregate("2150.0"));
        assertEquals("v****e", SensitiveMasker.aggregate("value"));
    }

    @Test
    @DisplayName("未知动作回落到掩码而不是原样返回")
    void unknownActionFallsBackToMask() {
        assertEquals("1****4", SensitiveMasker.apply("13800001234", "unknown-action"));
        assertEquals("13800001234", SensitiveMasker.apply("13800001234", SensitiveMasker.NONE));
        // 空值不抛错，缺字段不是错误
        assertEquals("", SensitiveMasker.apply("", SensitiveMasker.MASK));
        assertEquals(null, SensitiveMasker.apply(null, SensitiveMasker.MASK));
    }

    // ---------- 数据分级 ----------

    @Test
    @DisplayName("分级按属性定义推导：pii 优先，其次看值类型")
    void dataLevelFromAttribute() {
        assertEquals(DataLevel.PII, DataLevel.of(new SceneModel.AttributeDef(
                "lastFixAt", "最近定位时间", "timestamp", null, "last", "courier", true)));
        assertEquals(DataLevel.SENSITIVE, DataLevel.of(new SceneModel.AttributeDef(
                "consumeAvg7d", "近7日日均消费", "number", "元", "avg", "student", false)));
        assertEquals(DataLevel.INTERNAL, DataLevel.of(new SceneModel.AttributeDef(
                "status", "任务状态", "string", null, "last", "task", false)));
        assertEquals(DataLevel.PUBLIC, DataLevel.of(null));
    }

    @Test
    @DisplayName("分级可比较，默认脱敏动作与级别对应")
    void levelRankAndDefaultMask() {
        assertTrue(DataLevel.PII.atLeast(DataLevel.SENSITIVE));
        assertFalse(DataLevel.INTERNAL.atLeast(DataLevel.SENSITIVE));
        assertEquals("mask", DataLevel.PII.defaultMask());
        assertEquals("aggregate", DataLevel.SENSITIVE.defaultMask());
        assertEquals("none", DataLevel.PUBLIC.defaultMask());
    }

    // ---------- 门面 ----------

    @Test
    @DisplayName("门面默认关闭：脱敏仍按场景原来的 none 处理")
    void facadeDisabledKeepsValues() {
        ScenePrivacy privacy = ScenePrivacy.fromRuntime(null);
        assertFalse(privacy.perturbEnabled());
        assertEquals(100L, privacy.guard().perturbCount(100L, "nodeCount"));
        assertEquals("任意文本", privacy.mask("任意文本", DataLevel.SENSITIVE));
    }

    @Test
    @DisplayName("开启后配置成 none 也不放行 PII：覆盖方向只允许更严")
    void noneStillMasksPii() {
        RuntimeConfig runtime = new RuntimeConfig("default", "campus", "mock", "AMAP_KEY",
                new PrivacyConfig(true, 1.0d, 1.0d, SensitiveMasker.NONE, 20261126L));
        ScenePrivacy privacy = ScenePrivacy.fromRuntime(runtime);
        String masked = privacy.mask("13800001234", DataLevel.PII);
        assertNotEquals("13800001234", masked);
        assertTrue(masked.contains("****"));
        // 非 PII 级别尊重配置
        assertEquals("任意文本", privacy.mask("任意文本", DataLevel.SENSITIVE));
    }

    @Test
    @DisplayName("按属性 key 脱敏：字典里查不到时按 PII 处理")
    void maskByKeyFallsBackToPii() throws IOException {
        SceneModel scene = new SceneConfigLoader(engineRoot()).load("default", "location-service");
        ScenePrivacy privacy = ScenePrivacy.fromRuntime(new RuntimeConfig("default", "location-service",
                "mock", "AMAP_KEY", new PrivacyConfig(true, 1.0d, 1.0d, SensitiveMasker.MASK, 20261126L)));
        // lastFixAt 在 location-service 里登记为 pii
        String byKey = privacy.maskByKey("2026-11-25T20:29:40+08:00", scene, "lastFixAt");
        assertTrue(byKey.contains("****"), byKey);
        // 未登记的 key 也按 PII 遮
        assertTrue(privacy.maskByKey("13800001234", scene, "phoneUnknown").contains("****"));
    }

    @Test
    @DisplayName("对外描述不含种子：暴露种子等于给出反推噪声的钥匙")
    void describeHidesSeed() {
        ScenePrivacy privacy = ScenePrivacy.fromRuntime(new RuntimeConfig("default", "campus", "mock",
                "AMAP_KEY", new PrivacyConfig(true, 0.5d, 1.0d, SensitiveMasker.MASK, 20261126L)));
        Map<String, Object> out = privacy.describe();
        assertEquals(true, out.get("perturbEnabled"));
        assertEquals(0.5d, out.get("epsilon"));
        assertEquals(2.0d, out.get("noiseScale"));
        assertFalse(out.containsKey("seed"));
    }

    // ---------- 运行时配置解析 ----------

    @Test
    @DisplayName("运行时配置缺 privacy 段时按关闭处理，不动既有数值")
    void runtimeWithoutPrivacyIsDisabled(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Files.writeString(root.resolve("runtime.json"), "{\"defaultScene\":\"campus\"}");
        RuntimeConfig runtime = new SceneConfigLoader(root).loadRuntime();
        assertFalse(runtime.privacy().enabled());
        assertFalse(ScenePrivacy.fromRuntime(runtime).perturbEnabled());
    }

    @Test
    @DisplayName("运行时配置的 privacy 段能读全字段")
    void runtimeReadsPrivacyBlock(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Files.writeString(root.resolve("runtime.json"), """
                {"defaultScene":"campus","privacy":{"enabled":true,"epsilon":0.25,
                 "sensitivity":2.0,"maskAction":"hash","seed":7}}
                """);
        RuntimeConfig runtime = new SceneConfigLoader(root).loadRuntime();
        assertTrue(runtime.privacy().enabled());
        assertEquals(0.25d, runtime.privacy().epsilon(), 1e-12);
        assertEquals(2.0d, runtime.privacy().sensitivity(), 1e-12);
        assertEquals("hash", runtime.privacy().maskAction());
        assertEquals(7L, runtime.privacy().seed());
        assertTrue(runtime.guard().enabled());
    }

    @Test
    @DisplayName("epsilon 非法在加载期拒绝，不等到打开开关才发现")
    void runtimeRejectsBadEpsilon(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Files.writeString(root.resolve("runtime.json"),
                "{\"privacy\":{\"enabled\":true,\"epsilon\":0}}");
        SceneConfigException e = assertThrows(SceneConfigException.class,
                () -> new SceneConfigLoader(root).loadRuntime());
        assertTrue(e.getMessage().contains("epsilon"), e.getMessage());
    }

    @Test
    @DisplayName("maskAction 只接受四个登记取值")
    void runtimeRejectsUnknownMaskAction(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Files.writeString(root.resolve("runtime.json"),
                "{\"privacy\":{\"enabled\":true,\"maskAction\":\"encrypt\"}}");
        SceneConfigException e = assertThrows(SceneConfigException.class,
                () -> new SceneConfigLoader(root).loadRuntime());
        assertTrue(e.getMessage().contains("maskAction"), e.getMessage());
    }

    @Test
    @DisplayName("仓库里的 runtime.json 默认关闭，仓库自身不改变既有输出")
    void repoRuntimeDefaultsToDisabled() {
        RuntimeConfig runtime = new SceneConfigLoader(engineRoot()).loadRuntime();
        assertFalse(runtime.privacy().enabled(), "仓库配置里的隐私扰动必须默认关闭");
        assertEquals(PrivacyConfig.DEFAULT_EPSILON, runtime.privacy().epsilon(), 1e-12);
        assertEquals(PrivacyConfig.DEFAULT_SENSITIVITY, runtime.privacy().sensitivity(), 1e-12);
    }

    private Path copyEngine(Path dir) throws IOException {
        Path source = engineRoot();
        Path target = dir.resolve("engine");
        Files.createDirectories(target.resolve("scenes"));
        Files.copy(source.resolve("scene.schema.json"), target.resolve("scene.schema.json"));
        for (String name : List.of("campus", "service-dispatch", "service-errand", "location-service")) {
            Files.copy(source.resolve("scenes").resolve(name + ".json"),
                    target.resolve("scenes").resolve(name + ".json"));
        }
        return target;
    }
}

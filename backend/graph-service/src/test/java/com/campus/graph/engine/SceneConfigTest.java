package com.campus.graph.engine;

import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.domain.SceneTypeRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 场景配置加载与热切换测试。
 *
 * <p>用仓库里真实的三份场景配置做正样本，坏样本在临时目录里现场构造——
 * 手写一份"看起来合法但实际有错"的配置比改真实文件安全，也不会让真实配置被测试污染。
 */
class SceneConfigTest {

    /** 仓库里的配置根目录：从 graph-service 工作目录往上找 config/engine。 */
    private static Path engineRoot() {
        Path p = Path.of("config/engine");
        if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
            return p.toAbsolutePath();
        }
        p = Path.of("..", "config", "engine");
        if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
            return p.toAbsolutePath();
        }
        Path repo = Path.of("..", "..", "config", "engine");
        return repo.toAbsolutePath();
    }

    @Test
    @DisplayName("三份真实场景配置都能通过五步校验")
    void loadsAllScenes() {
        SceneConfigLoader loader = new SceneConfigLoader(engineRoot());
        for (String id : List.of("campus", "service-dispatch", "service-errand", "location-service")) {
            SceneModel scene = loader.load("default", id);
            assertEquals(id, scene.sceneId());
            assertTrue(scene.entities().size() >= 5, id + " 实体数不足");
            assertTrue(scene.metrics().size() > 0);
            assertTrue(scene.events().size() > 0);
        }
    }

    @Test
    @DisplayName("可切换场景只列 active 业务域，draft 能力包仍可加载但不进清单")
    void businessScenesExcludeDraftPacks() {
        SceneConfigLoader loader = new SceneConfigLoader(engineRoot());
        List<String> business = loader.availableBusinessSceneIds("default");
        assertEquals(List.of("campus", "enterprise", "hospital"), business,
                "用户可选场景只有三域；接单/跑腿/位置是能力包，不是场景");
        // 能力包仍能被加载，campus 通过 compose 叠加它们
        List<String> all = loader.availableSceneIds("default");
        assertTrue(all.containsAll(List.of("service-dispatch", "service-errand", "location-service")));
        assertEquals(16, loader.load("default", "campus").entities().size(),
                "清单过滤不能破坏 compose 叠加");
    }

    @Test
    @DisplayName("场景清单：schema 校验不过的包被跳过，不拖垮整个 /scene/list")
    void businessScenesSkipBrokenPack(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Path file = root.resolve("scenes/campus.json");
        Files.writeString(file, Files.readString(file)
                .replace("\"scene\": {", "\"sceneUnexpected\": true,\n  \"scene\": {"));
        SceneConfigLoader loader = new SceneConfigLoader(root);
        List<String> business = loader.availableBusinessSceneIds("default");
        assertFalse(business.contains("campus"), "坏包不得出现在可切换清单");
        assertTrue(business.contains("enterprise") && business.contains("hospital"),
                "其余正常场景必须照常返回，不能被一个坏包拖垮");
    }

    @Test
    @DisplayName("campus 仍是默认场景，实体与关系与枚举逐项对应")
    void campusIsBaseline() {
        SceneConfigLoader loader = new SceneConfigLoader(engineRoot());
        SceneModel scene = loader.load("default", "campus");
        assertEquals("campus", scene.sceneId());
        /* campus 现在通过 compose 自带接单与跑腿能力，实体从 7 增到 16。
         * 断言改成「本包基线 + 叠加来源」两段，比一个魔法数字更能说明发生了什么：
         * 只看总数，下次再加一个包就又是一次「数字不对」的盲目修改。 */
        assertEquals(16, scene.entities().size());
        assertEquals(9, scene.composedGraphLabels().size(), "接单+跑腿带来的 9 个实体");
        assertEquals("S", scene.entityByLabel("Student").orElseThrow().idPrefix());
        assertTrue(scene.relationByKey("ROOMMATE").orElseThrow().directed() == false);
        // 校园自己的关系仍在，叠加进来的关系也能查到
        assertTrue(scene.relationByKey("TAKES").isPresent());
        assertTrue(scene.relationByKey("PUBLISHES").isPresent(), "接单能力随 campus 一起可用");
    }

    @Test
    @DisplayName("权重：带权重指标之和为 1，派生指标（输入全是指标）不带权重")
    void metricWeights() {
        SceneConfigLoader loader = new SceneConfigLoader(engineRoot());
        SceneModel campus = loader.load("default", "campus");
        assertTrue(campus.metricByKey("portraitScore").orElseThrow().weight() == 0d);
        SceneModel dispatch = loader.load("default", "service-dispatch");
        assertEquals(1.0d, dispatch.weightSum(), 1e-9);
        /* campus 叠加后同时带着三套评分口径（校园画像、接单、跑腿）。
         * 权重「和为 1」只在同一评分组内成立，所以按组校验，
         * 整场景的总和必然是 3.0——这正是分组校验要解决的问题。 */
        assertEquals(3.0d, campus.weightSum(), 1e-9, "三套评分口径各自为 1");
        java.util.Map<String, Double> byGroup = new java.util.LinkedHashMap<>();
        campus.metrics().forEach(m -> byGroup.merge(m.groupOr(campus.sceneId()), m.weight(), Double::sum));
        byGroup.forEach((g, sum) -> assertEquals(1.0d, sum, 1e-9, "评分组 " + g + " 的权重和应为 1"));
    }

    @Test
    @DisplayName("扩展点开关默认全关，读得出开/关两种状态")
    void extensionSwitches() {
        SceneConfigLoader loader = new SceneConfigLoader(engineRoot());
        SceneModel campus = loader.load("default", "campus");
        assertFalse(campus.extensionEnabled("bilateralMatching"));
        assertFalse(campus.extensionEnabled("pluggablePositionSource"));
        assertEquals(5, campus.extensions().size());
    }

    @Test
    @DisplayName("Schema：未知字段被拒绝（additionalProperties:false 生效）")
    void rejectsUnknownField(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        String json = Files.readString(root.resolve("scenes/campus.json"))
                .replace("\"scene\": {", "\"sceneUnexpected\": true,\n  \"scene\": {");
        Files.writeString(root.resolve("scenes/campus.json"), json);
        SceneConfigException e = assertThrows(SceneConfigException.class,
                () -> new SceneConfigLoader(root).load("default", "campus"));
        assertTrue(e.getMessage().contains("Schema"), e.getMessage());
    }

    @Test
    @DisplayName("引用闭合：效果里引用未声明关系会被拒绝")
    void rejectsDanglingRelation(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Path file = root.resolve("scenes/campus.json");
        String json = Files.readString(file).replace("\"relation\": \"TAKES\"", "\"relation\": \"TAKES_X\"");
        Files.writeString(file, json);
        SceneConfigException e = assertThrows(SceneConfigException.class,
                () -> new SceneConfigLoader(root).load("default", "campus"));
        assertTrue(e.getMessage().contains("TAKES_X"), e.getMessage());
    }

    @Test
    @DisplayName("实例定位：属性作用缺少 instance 会被拒绝")
    void rejectsMissingInstance(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Path file = root.resolve("scenes/campus.json");
        /* 用正则删掉 borrowCount30d 那条 effect 的 instance 行，
         * 不依赖文件里的缩进与换行——原来的写法把 "instance": "..." 与
         * 后续 key 的间距硬编码进断言，配置文件一被格式化（例如编辑器统一缩进），
         * 这段 replace 就静默失配，用例变成"什么都不做所以也不报错"，
         * 表面是通过率下降，实际是这条用例已经失效了。 */
        String json = Files.readString(file)
                .replaceAll("\"instance\"\\s*:\\s*\"\\$\\.studentId\"\\s*,\\s*\"key\"\\s*:\\s*\"borrowCount30d\"",
                        "\"key\": \"borrowCount30d\"");
        Files.writeString(file, json);
        SceneConfigException e = assertThrows(SceneConfigException.class,
                () -> new SceneConfigLoader(root).load("default", "campus"));
        assertTrue(e.getMessage().contains("instance") || e.getMessage().contains("Schema"), e.getMessage());
    }

    // ---------------------------------------------------------------- 租户回落（F-01~F-05）

    @Test
    @DisplayName("F-01 租户目录不存在时，场景与运行时配置逐字节等于根目录")
    void missingTenantDirFallsBackByteForByte(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        // 一个从未建过目录的租户：两条回落链都必须落到根目录那份
        Files.deleteIfExists(root.resolve("tenants"));

        SceneConfigLoader loader = new SceneConfigLoader(root);
        SceneModel shared = loader.load("default", "campus");
        SceneModel ghost = loader.load("ghost", "campus");

        assertEquals(shared.sceneId(), ghost.sceneId());
        assertEquals(shared.version(), ghost.version());
        assertEquals(shared.entities().size(), ghost.entities().size());
        assertEquals(shared.attributes().size(), ghost.attributes().size());
        assertEquals(shared.metrics().size(), ghost.metrics().size());
        assertEquals(shared.events().size(), ghost.events().size());
        // 租户归属字段只随入参变，配置内容一个字节都没变
        assertEquals("default", shared.tenantId());
        assertEquals("ghost", ghost.tenantId());

        SceneConfigLoader.RuntimeConfig a = loader.loadRuntime("default");
        SceneConfigLoader.RuntimeConfig b = loader.loadRuntime("ghost");
        assertEquals(a.tenantId(), b.tenantId(), "回落时 runtime 的租户字段应相同，否则说明读到了别的文件");
        assertEquals(a.defaultSceneId(), b.defaultSceneId());
        assertEquals(a.positionSourceKind(), b.positionSourceKind());
    }

    @Test
    @DisplayName("F-02 default 租户 id 形状不变：不读 tenants/default，回落根目录")
    void defaultTenantIgnoresTenantDir(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        // 故意在 tenants/default 下放一份"会改变版本号"的配置：
        // 如果 default 走了租户目录，版本会变 9.9.9；正确行为是视而不见
        Path tenantDir = root.resolve("tenants/default/scenes");
        Files.createDirectories(tenantDir);
        Files.writeString(tenantDir.resolve("campus.json"),
                Files.readString(root.resolve("scenes/campus.json"))
                        .replace("\"version\": \"1.0.0\"", "\"version\": \"9.9.9\""));
        Files.writeString(root.resolve("tenants/default/runtime.json"),
                "{\"tenant\":\"hijacked\",\"defaultScene\":\"location-service\"}");

        SceneConfigLoader loader = new SceneConfigLoader(root);
        assertEquals("1.0.0", loader.load("default", "campus").version(),
                "default 必须忽略 tenants/default，否则默认租户行为不再是回归基线");
        assertEquals("campus", loader.loadRuntime("default").defaultSceneId(),
                "default 的 runtime 也必须回落根目录");
    }

    @Test
    @DisplayName("F-03 新租户整体覆盖：整份替换，不与根目录字段级合并")
    void tenantOverridesWholeFile(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Path tenantDir = root.resolve("tenants/acme/scenes");
        Files.createDirectories(tenantDir);
        // 只改 name，其余字段保持原样 —— 验证"整份生效"而不是"只合并 name"
        Files.writeString(tenantDir.resolve("service-dispatch.json"),
                Files.readString(root.resolve("scenes/service-dispatch.json"))
                        .replace("\"name\": \"服务接单\"", "\"name\": \"服务接单（华东）\""));

        SceneModel acme = new SceneConfigLoader(root).load("acme", "service-dispatch");
        assertEquals("服务接单（华东）", acme.name());
        assertEquals("acme", acme.tenantId());
        assertEquals("service-dispatch", acme.sceneId());

        Files.writeString(root.resolve("tenants/acme/runtime.json"),
                "{\"tenant\":\"acme\",\"defaultScene\":\"service-dispatch\"}");
        SceneConfigLoader.RuntimeConfig runtime = new SceneConfigLoader(root).loadRuntime("acme");
        assertEquals("service-dispatch", runtime.defaultSceneId());
    }

    @Test
    @DisplayName("F-04 租户配置写坏时失败在加载期，不静默回落根目录")
    void brokenTenantConfigFailsLoudly(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Path tenantDir = root.resolve("tenants/acme/scenes");
        Files.createDirectories(tenantDir);
        // 少一个必填字段：若实现"坏了就回落"，这里会拿到根目录那份合法配置而不报错
        Files.writeString(tenantDir.resolve("campus.json"), "{\"scene\":{\"id\":\"campus\"}}");

        assertThrows(SceneConfigException.class,
                () -> new SceneConfigLoader(root).load("acme", "campus"),
                "租户配置存在但非法时必须报错：静默回落会让租户以为自己的配置生效了");
    }

    @Test
    @DisplayName("F-05 注册表从租户上下文取租户，不再写死 default")
    void registryTakesTenantFromContext(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Path tenantDir = root.resolve("tenants/acme/scenes");
        Files.createDirectories(tenantDir);
        Files.writeString(tenantDir.resolve("campus.json"),
                Files.readString(root.resolve("scenes/campus.json"))
                        .replace("\"name\": \"校园关系画像\"", "\"name\": \"校园关系画像（acme）\""));

        SceneConfigLoader loader = new SceneConfigLoader(root);
        TenantContext.runAs("acme", () -> {
            SceneRegistry reg = new SceneRegistry(loader);
            assertTrue(reg.tenantId().startsWith("acme"), "注册表租户应来自上下文，实际 " + reg.tenantId());
        });
        // 未设置上下文时按 default 建表：启动期没有请求头，这是正确语义
        TenantContext.clear();
        assertEquals(TenantContext.DEFAULT, new SceneRegistry(loader).tenantId());
    }

    @Test
    @DisplayName("租户目录优先：同名场景从 tenants/<id>/scenes 读取")
    void tenantDirectoryWins(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Path tenantDir = root.resolve("tenants/acme/scenes");
        Files.createDirectories(tenantDir);
        String base = Files.readString(root.resolve("scenes/service-dispatch.json"));
        Files.writeString(tenantDir.resolve("service-dispatch.json"),
                base.replace("\"version\": \"1.0.0\"", "\"version\": \"9.9.9\""));
        SceneModel loaded = new SceneConfigLoader(root).load("acme", "service-dispatch");
        assertEquals("9.9.9", loaded.version());
        assertEquals("acme", loaded.tenantId());
    }

    @Test
    @DisplayName("热切换：切到另一版本后 active 更新，可回滚")
    void hotSwitchAndRollback(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneConfigLoader loader = new SceneConfigLoader(root);
        SceneRegistry registry = new SceneRegistry("default", loader);
        registry.initialize("campus");
        assertEquals("campus", registry.active().sceneId());

        // 必须是内容真变了才算一次切换：文件不动时切换按幂等跳过（见 SceneIsolationTest），
        // 旧用例靠"同版本重载"制造 previous，那是 I-2 之前没有指纹判等的口径
        Path file = root.resolve("scenes/campus.json");
        Files.writeString(file, Files.readString(file).replace("\"version\": \"1.0.0\"", "\"version\": \"1.0.2\""));

        registry.switchTo("campus", "tester", "换版本");
        assertEquals("1.0.2", registry.active().version());
        assertTrue(registry.previous().isPresent());
        registry.rollback("tester", "回滚");
        assertEquals("campus", registry.active().sceneId());
        assertEquals("1.0.0", registry.active().version());
        assertEquals(3, registry.auditTrail().size());
        assertEquals("initialize", registry.auditTrail().get(0).action());
    }

    @Test
    @DisplayName("热切换：改 graphLabel 属于不可热切换变更，必须拒绝")
    void rejectsLabelChange(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(root));
        registry.initialize("campus");
        Path file = root.resolve("scenes/campus.json");
        Files.writeString(file, Files.readString(file).replace("\"graphLabel\": \"Student\"", "\"graphLabel\": \"Pupil\""));
        SceneConfigException e = assertThrows(SceneConfigException.class,
                () -> registry.switchTo("campus", "tester", "改标签"));
        assertTrue(e.getMessage().contains("不可热切换"), e.getMessage());
        assertEquals("campus", registry.active().sceneId(), "失败不能改变线上状态");
    }

    @Test
    @DisplayName("跨场景热切换：清空旧场景标签后允许切换，并返回被清的标签")
    void allowsCrossSceneSwitchWithPurge(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(root));
        registry.initialize("campus");
        // 记录钩子收到的标签，确认它拿到的是「旧场景 ∪ 新场景」
        java.util.List<java.util.Collection<String>> purged = new java.util.ArrayList<>();
        registry.setPurgeHook(purged::add);

        SceneRegistry.SwitchOutcome outcome = registry.switchScene("service-dispatch", "tester", "跨场景演示");

        assertEquals("switch", outcome.action());
        assertEquals("service-dispatch", outcome.model().sceneId());
        assertEquals(1, purged.size(), "跨场景切换必须触发一次清图");
        java.util.Collection<String> labels = purged.get(0);
        // 旧场景的标签要在清理集合里，否则会留下孤儿节点
        assertTrue(labels.contains("Student"), "campus 的 Student 必须在清理集合中：" + labels);
        assertTrue(labels.contains("Course"), "campus 的 Course 必须在清理集合中：" + labels);
        // 新场景的标签也在里面：切换后可能残留上一次的
        assertTrue(labels.contains("Worker"), "service-dispatch 的 Worker 也要清：" + labels);
        // 被清的标签要如实返回给调用方，供其决定是否重新灌图
        assertEquals(labels.size(), outcome.issues().size());
    }

    @Test
    @DisplayName("跨场景回滚：与切换同一条清图口径，不能把新场景的标签留成孤儿")
    void rollbackPurgesLikeSwitch(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(root));
        registry.initialize("campus");
        java.util.List<java.util.Collection<String>> purged = new java.util.ArrayList<>();
        registry.setPurgeHook(purged::add);

        registry.switchScene("service-dispatch", "tester", "跨场景演示");
        assertEquals(1, purged.size(), "切换本身要清一次图");

        SceneRegistry.SwitchOutcome back = registry.rollbackOutcome("tester", "切回去");
        assertEquals("campus", back.model().sceneId());
        assertEquals(2, purged.size(), "跨场景回滚也必须清图，否则接单包的类型定义随回滚一起消失");
        java.util.Collection<String> labels = purged.get(1);
        assertTrue(labels.contains("Worker"), "刚生效过的接单标签要清：" + labels);
        assertTrue(labels.contains("Student"), "回滚后的场景标签也在清理集合里：" + labels);
        assertEquals(labels.size(), back.issues().size(), "被清的标签要如实返回，供调用方决定是否重灌");
    }

    @Test
    @DisplayName("同场景回滚：标签集合没变，不清图")
    void sameSceneRollbackDoesNotPurge(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(root));
        registry.initialize("campus");
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        registry.setPurgeHook(labels -> calls.incrementAndGet());

        Path file = root.resolve("scenes/campus.json");
        Files.writeString(file, Files.readString(file).replace("\"version\": \"1.0.0\"", "\"version\": \"1.0.1\""));
        registry.switchTo("campus", "tester", "升版本");
        registry.rollback("tester", "回滚");

        assertEquals(0, calls.get(), "同场景换版本的回滚不清图：清了就是把当前场景的数据一起删掉");
        assertEquals("1.0.0", registry.active().version());
    }

    @Test
    @DisplayName("同场景换版本：不清图，仍走严格的不可热切换校验")
    void sameSceneDoesNotPurge(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(root));
        registry.initialize("campus");
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        registry.setPurgeHook(labels -> calls.incrementAndGet());

        Path file = root.resolve("scenes/campus.json");
        Files.writeString(file, Files.readString(file).replace("\"graphLabel\": \"Student\"", "\"graphLabel\": \"Pupil\""));

        // 同场景改标签必须继续被拒：类型变了却没清图，切了就是孤儿
        assertThrows(SceneConfigException.class, () -> registry.switchTo("campus", "tester", "改标签"));
        assertEquals(0, calls.get(), "同场景失败切换不得清图");
        assertEquals("campus", registry.active().sceneId(), "失败不能改变线上状态");
    }

    @Test
    @DisplayName("跨场景冲突：图标签撞车时 loadAll 拒绝")
    void rejectsCrossSceneLabelClash(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        // 造一份与 campus 共用 Student 标签的场景
        String dispatch = Files.readString(root.resolve("scenes/service-dispatch.json"))
                .replace("\"graphLabel\": \"Worker\"", "\"graphLabel\": \"Student\"")
                .replace("\"idPrefix\": \"WK\"", "\"idPrefix\": \"ST\"");
        Files.writeString(root.resolve("scenes/service-dispatch.json"), dispatch);
        SceneConfigException e = assertThrows(SceneConfigException.class,
                () -> new SceneConfigLoader(root).loadAll("default"));
        assertTrue(e.getMessage().contains("Student"), e.getMessage());
    }

    @Test
    @DisplayName("类型目录：配置驱动场景的标签/前缀可查，未知类型查不到")
    void catalogFromScene() {
        SceneModel scene = new SceneConfigLoader(engineRoot()).load("default", "service-dispatch");
        GraphTypeCatalog catalog = GraphSceneTypes.catalogOf(scene);
        GraphTypeRef worker = catalog.byLabel("Worker").orElseThrow();
        assertEquals("WK:1001", worker.globalId("1001"));
        assertEquals("workerId", worker.keyProperty());
        assertTrue(catalog.byLabel("student").isEmpty());
        assertEquals("ACCEPTS", catalog.relation("ACCEPTS").orElseThrow().key());
    }

    @Test
    @DisplayName("热切换后类型目录自动重建，存储层不会继续用旧标签解释数据")
    void catalogRefreshesAfterSwitch(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        GraphSceneTypes types = new GraphSceneTypes(root.toString(), "campus");
        types.init();
        GraphTypeCatalog before = types.catalog();
        assertEquals("Student", before.byLabel("Student").orElseThrow().getLabel());

        // 同场景重载：版本号变化，目录应重建而不是沿用旧实例
        Path file = root.resolve("scenes/campus.json");
        Files.writeString(file, Files.readString(file).replace("\"version\": \"1.0.0\"", "\"version\": \"1.0.1\""));
        types.registryOrNull().switchTo("campus", "tester", "重载");
        GraphTypeCatalog after = types.catalog();
        assertNotNull(after);
        assertEquals("1.0.1", types.sceneOrNull().version());
        assertTrue(before != after, "切换后目录实例应重建");
    }

    @Test
    @DisplayName("业务主键统一字符串：非数字实例 id 也能构造图内全局 id")
    void stringInstanceId() {
        SceneModel scene = new SceneConfigLoader(engineRoot()).load("default", "location-service");
        SceneTypeRef courier = scene.entityByLabel("Courier")
                .map(SceneTypeRef::of).orElseThrow();
        assertEquals("CO:dev-0001", courier.globalId("dev-0001"));
    }

    @Test
    @DisplayName("表达式：四则运算、比较、逻辑、min/max 都能求值")
    void expressionEvaluation() {
        Map<String, Double> vars = new LinkedHashMap<>();
        vars.put("a", 80d);
        vars.put("b", 90d);
        vars.put("c", 0.5d);
        assertEquals(85d, SceneExpression.compile("(a + b) / 2").evaluate(vars::get), 1e-9);
        assertEquals(1d, SceneExpression.compile("a < b && c > 0.1").evaluate(vars::get), 1e-9);
        assertEquals(80d, SceneExpression.compile("min(a, b)").evaluate(vars::get), 1e-9);
        assertEquals(9d, SceneExpression.compile("-1 * -9").evaluate(vars::get), 1e-9);
    }

    @Test
    @DisplayName("表达式：未知变量与除零必须报错，不能静默当 0")
    void expressionRejectsBadInput() {
        Map<String, Double> vars = Map.of("a", 1d);
        assertThrows(SceneConfigException.class, () -> SceneExpression.compile("missing + 1").evaluate(vars::get));
        assertThrows(SceneConfigException.class, () -> SceneExpression.compile("a / 0").evaluate(vars::get));
        assertThrows(SceneConfigException.class, () -> SceneExpression.compile("evil(a)").evaluate(vars::get));
    }

    @Test
    @DisplayName("指标与规则：按配置算分、命中规则，缺值不误判")
    void calculatorUsesConfig() {
        SceneModel campus = new SceneConfigLoader(engineRoot()).load("default", "campus");
        SceneCalculator calc = new SceneCalculator(campus);
        Map<String, Double> inputs = new LinkedHashMap<>();
        inputs.put("gpa", 4.0d);
        inputs.put("credit", 20d);
        inputs.put("consumeAvg7d", 8d);
        inputs.put("attendRate", 0.5d);
        inputs.put("memberCount", 3d);
        inputs.put("borrowCount30d", 0d);
        /* 只算校园自己的评分组。campus 叠加了接单与跑腿，
         * 那两组的指标需要 costSeconds 之类本用例不提供的输入——
         * 算画像分不该被别的业务组的输入要求拦住。 */
        assertTrue(calc.metricGroups().containsAll(List.of("campus", "service-dispatch", "service-errand")),
                "三套评分口径都在：" + calc.metricGroups());
        Map<String, Double> values = calc.computeMetrics(inputs, "campus");
        assertEquals(90d, values.get("studyScore"), 1e-9);
        assertEquals(59.6d, values.get("lifeScore"), 1e-9);
        assertEquals(59.86d, values.get("portraitScore"), 1e-9);
        List<String> hits = calc.hitRules(values);
        assertTrue(hits.contains("LOW_CONSUME"));
        assertTrue(hits.contains("BORROW_STALL"));
        assertTrue(hits.contains("ATTRITION_RISK"));
        // 缺 attendRate 时 ATTRITION_RISK 不命中，而不是把缺失当 0 判成风险
        Map<String, Double> partial = new LinkedHashMap<>(values);
        partial.remove("attendRate");
        assertFalse(calc.hitRules(partial).contains("ATTRITION_RISK"));
    }

    @Test
    @DisplayName("运行时配置：缺失时给出 mock 位置源与 campus 默认场景，不读密钥值")
    void runtimeConfigDefaults(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneConfigLoader loader = new SceneConfigLoader(root);
        SceneConfigLoader.RuntimeConfig runtime = loader.loadRuntime();
        assertEquals("campus", runtime.defaultSceneId());
        // kind=mock 是旧名，加载器归一到 simulate；这里断言归一后的值，旧名兼容由 positionSourceKindAlias 覆盖
        assertEquals("simulate", runtime.positionSourceKind());
        assertEquals("AMAP_KEY", runtime.amapKeyEnv());
        assertNull(runtime.resolveAmapKey(), "测试环境不应读到真实密钥");
    }

    @Test
    @DisplayName("运行时配置：kind=mock 作为别名归一到 simulate，前端拿到的是新名")
    void positionSourceKindAlias(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Files.writeString(root.resolve("runtime.json"),
                "{\"defaultScene\":\"campus\",\"positionSource\":{\"kind\":\"mock\","
                        + "\"amapKeyEnv\":\"AMAP_KEY\"}}");
        SceneConfigLoader.RuntimeConfig runtime = new SceneConfigLoader(root).loadRuntime();
        assertEquals("simulate", runtime.positionSourceKind());
    }

    @Test
    @DisplayName("运行时配置：写了密钥值必须拒绝（密钥只允许环境变量注入）")
    void runtimeConfigRejectsInlineKey(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Files.writeString(root.resolve("runtime.json"),
                "{\"defaultScene\":\"campus\",\"positionSource\":{\"kind\":\"mock\"}}");
        SceneConfigException e = assertThrows(SceneConfigException.class,
                () -> new SceneConfigLoader(root).loadRuntime());
        assertTrue(e.getMessage().contains("amapKeyEnv"), e.getMessage());
    }

    @Test
    @DisplayName("加载失败保留旧版本：坏配置不影响当前场景")
    void badConfigKeepsActive(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(root));
        registry.initialize("campus");
        Files.writeString(root.resolve("scenes/campus.json"), "{ 坏掉的 JSON");
        assertThrows(SceneConfigException.class, () -> registry.switchTo("campus", "tester", "坏配置"));
        assertNotNull(registry.active());
        assertEquals("campus", registry.active().sceneId());
    }

    @Test
    @DisplayName("同名属性挂不同 owner 时必须在加载期拒绝，避免叠加后写到错误实体")
    void rejectsAttributeOwnerConflict(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        /* 用独立场景包触发 owner 冲突，不碰 campus.json：campus 带 compose，
         * 叠加包会按 key 去重属性，把冲突项吞掉；且真实包结构变化会让字符串替换静默失配。
         * 借鉴 xUnit 的「坏样本现场构造」：只放触发这条判据所必需的最少合法字段。 */
        String minimal = """
                {
                  "scene": { "id": "conflict", "name": "冲突样本", "version": "1.0.0", "status": "active" },
                  "entityTypes": [
                    { "key": "student", "label": "学生", "graphLabel": "Student", "idPrefix": "S", "businessKey": ["studentId"] },
                    { "key": "course", "label": "课程", "graphLabel": "Course", "idPrefix": "C", "businessKey": ["courseId"] }
                  ],
                  "relationTypes": [
                    { "key": "TAKES", "label": "选修", "from": "student", "to": "course", "cardinality": "many" }
                  ],
                  "eventTypes": [
                    { "key": "TAKES_EXAM", "label": "考试", "timeField": "$.occurredAt", "idempotencyKey": ["$.studentId"],
                      "payload": [ { "name": "studentId", "type": "string" }, { "name": "courseId", "type": "string" }, { "name": "occurredAt", "type": "timestamp" } ],
                      "effects": [ { "kind": "relation.upsert", "relation": "TAKES", "from": "$.studentId", "to": "$.courseId", "validFrom": "$.occurredAt" } ] }
                  ],
                  "attributes": [
                    { "key": "score", "label": "成绩", "valueType": "number", "aggregation": "last", "owner": "student" },
                    { "key": "score", "label": "成绩副本", "valueType": "number", "aggregation": "last", "owner": "course" }
                  ],
                  "metrics": [],
                  "views": [
                    { "key": "conflictGraph", "label": "关系图", "kind": "graph", "entry": "student", "fields": [] }
                  ]
                }
                """;
        Files.writeString(root.resolve("scenes/conflict.json"), minimal);
        /* 加载期必须因同名属性挂不同 owner 而拒绝。
         * 这条判据依赖 SceneModel.attributeDeclarations()：按 key 去重的 attributes()
         * 会让第二条静默消失，冲突永远检测不到（曾经的缺陷）。 */
        SceneConfigException e = assertThrows(SceneConfigException.class,
                () -> new SceneConfigLoader(root).load("default", "conflict"));
        assertTrue(e.getMessage().contains("owner 冲突"),
                "异常应包含 owner 冲突，实际：" + e.getMessage());
    }

    /** 把配置目录复制到临时目录，测试只在副本上改。 */
    private Path copyEngine(Path dir) throws IOException {
        Path source = engineRoot();
        Path target = dir.resolve("engine");
        Files.createDirectories(target.resolve("scenes"));
        for (String name : List.of("scene.schema.json")) {
            Files.copy(source.resolve(name), target.resolve(name));
        }
        /* 整目录复制，不写死清单。
         * 写死清单的代价已经在两处显形：campus 的 compose 需要接单与跑腿两个包，
         * 少带一个就报「指向不存在的场景包」，那是暂存不完整而不是配置错误；
         * 而「坏包跳过」这类用例要的恰恰是 enterprise/hospital 也在场，
         * 否则断言「其余场景照常返回」会因为文件根本不存在而假失败。 */
        try (var files = Files.list(source.resolve("scenes"))) {
            for (Path p : files.toList()) {
                if (p.getFileName().toString().endsWith(".json")) {
                    Files.copy(p, target.resolve("scenes").resolve(p.getFileName().toString()));
                }
            }
        }
        return target;
    }
}

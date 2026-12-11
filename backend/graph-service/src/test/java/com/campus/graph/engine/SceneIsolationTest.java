package com.campus.graph.engine;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * I-2 多租户场景隔离框架：形式化校验、场景切换幂等、租户隔离。
 *
 * <p>与 {@code SceneConfigTest} 的分工：那边测"配置怎么读、引用怎么闭合"，
 * 这边测三件在多租户下才会暴露的事：
 * <ol>
 *   <li>校验结论是结构化对象，能在不生效的前提下回答"这份配置能不能切"；</li>
 *   <li>同内容重复切换是空操作——不改引用、不记审计、不动 previous；</li>
 *   <li>两个租户各自的场景注册表互不可见，切 A 不影响 B。</li>
 * </ol>
 */
class SceneIsolationTest {

    @AfterEach
    void clearTenant() {
        // ThreadLocal 不清理会让后续用例继承上一个租户，隔离缺陷反而被掩盖
        TenantContext.clear();
    }

    /** 仓库里的配置根目录：与既有用例同一取法，mvn 从模块目录跑也能找到。 */
    private static Path engineRoot() {
        for (String candidate : List.of("config/engine", "../config/engine", "../../config/engine")) {
            Path p = Path.of(candidate);
            if (Files.isRegularFile(p.resolve("scene.schema.json"))) {
                return p.toAbsolutePath();
            }
        }
        throw new IllegalStateException("找不到 config/engine");
    }

    /** 把配置目录复制到临时目录：用例只改副本，不碰仓库里的真实配置。 */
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

    // ------------------------------------------------------------------ 形式化校验

    @Test
    @DisplayName("校验通过时返回指纹；同一份文件两次校验指纹相同")
    void verifyPassesWithStableDigest() {
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(engineRoot()));
        registry.initialize("campus");

        SceneValidationReport first = registry.verify("campus");
        SceneValidationReport second = registry.verify("campus");

        assertTrue(first.passed(), "真实配置应通过校验");
        assertNotNull(first.configDigest());
        assertEquals(64, first.configDigest().length(), "SHA-256 十六进制应为 64 位");
        assertEquals(first.configDigest(), second.configDigest(), "同一份文件两次校验指纹必须一致");
        assertTrue(first.summary().startsWith("PASS"), first.summary());
    }

    @Test
    @DisplayName("校验失败时给出问题清单与 null 指纹，且不改变线上场景")
    void verifyFailureKeepsActiveScene(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(root));
        registry.initialize("campus");
        SceneModel before = registry.active();

        Files.writeString(root.resolve("scenes/campus.json"), "{ 坏掉的 JSON");
        SceneValidationReport report = registry.verify("campus");

        assertFalse(report.passed());
        assertNull(report.configDigest(), "校验不过的配置不该带一个看起来可信的指纹");
        assertFalse(report.issues().isEmpty(), "失败必须带问题清单，否则无法定位");
        assertSame(before, registry.active(), "只校验不生效：线上场景一个字节都不能变");
        assertTrue(registry.previous().isEmpty(), "校验不能产生 previous，否则回滚会滚到不存在的版本");
    }

    @Test
    @DisplayName("校验不改变审计：只校验不产生切换记录")
    void verifyDoesNotWriteAudit() {
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(engineRoot()));
        registry.initialize("campus");
        int before = registry.auditTrail().size();

        registry.verify("campus");
        registry.verify("no-such-scene");

        assertEquals(before, registry.auditTrail().size(), "校验是只读动作，不该留下切换审计");
    }

    // ------------------------------------------------------------------ 切换幂等

    @Test
    @DisplayName("同内容重复切换：第二次是空操作，不记审计、不动 previous")
    void repeatedSwitchIsIdempotent(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(root));
        registry.initialize("campus");

        SceneRegistry.SwitchOutcome first = registry.switchScene("campus", "tester", "重载");
        SceneRegistry.SwitchOutcome second = registry.switchScene("campus", "tester", "再重载一次");

        // 第一次即使用同一份文件也算真实切换吗？不算——内容没变，幂等从第一次就成立
        assertTrue(first.idempotent(), "内容未变的切换从第一次就该是空操作");
        assertTrue(second.idempotent());
        assertEquals("noop", second.action());
        assertSame(first.model(), second.model(), "空操作返回同一个生效实例，不是重建的新实例");
        assertEquals(1, registry.auditTrail().size(), "只有初始化一条，幂等跳转不入审计");
        assertTrue(registry.previous().isEmpty(), "没有真实切换就不该有 previous");
    }

    @Test
    @DisplayName("内容真变了才切换：改版本号后切换生效并留下审计与 previous")
    void realChangeSwitchesAndAudits(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(root));
        registry.initialize("campus");
        SceneModel before = registry.active();

        Path file = root.resolve("scenes/campus.json");
        Files.writeString(file, Files.readString(file).replace("\"version\": \"1.0.0\"", "\"version\": \"1.0.1\""));
        SceneRegistry.SwitchOutcome outcome = registry.switchScene("campus", "tester", "改版本");

        assertFalse(outcome.idempotent());
        assertEquals("switch", outcome.action());
        assertNotSame(before, outcome.model());
        assertEquals("1.0.1", registry.active().version());
        assertSame(before, registry.previous().orElseThrow(), "previous 必须是切换前那份实例");
        assertEquals(2, registry.auditTrail().size());
        assertEquals("switch", registry.auditTrail().get(1).action());
    }

    @Test
    @DisplayName("切换后再切回同一内容：指纹判等成立，第二次仍是空操作")
    void switchBackSameContentIsNoop(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(root));
        registry.initialize("campus");
        Path file = root.resolve("scenes/campus.json");
        String original = Files.readString(file);

        Files.writeString(file, original.replace("\"version\": \"1.0.0\"", "\"version\": \"1.0.1\""));
        registry.switchScene("campus", "tester", "升版本");
        // 改回原内容：指纹回到与 1.0.0 相同，但当前生效的是 1.0.1，内容不同 → 必须真实切换
        Files.writeString(file, original);
        SceneRegistry.SwitchOutcome back = registry.switchScene("campus", "tester", "回退内容");

        assertFalse(back.idempotent(), "回到旧内容也是一次真实变更");
        assertEquals("1.0.0", registry.active().version());
        // 此时再切一次同样的内容，才是空操作
        assertTrue(registry.switchScene("campus", "tester", "重复").idempotent());
    }

    @Test
    @DisplayName("失败不改变线上状态：坏配置切换被拒后仍是旧版本")
    void failedSwitchKeepsPreviousActive(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        SceneRegistry registry = new SceneRegistry("default", new SceneConfigLoader(root));
        registry.initialize("campus");
        SceneModel before = registry.active();

        Files.writeString(root.resolve("scenes/campus.json"), "{ 坏掉的 JSON");
        assertThrows(SceneConfigException.class, () -> registry.switchScene("campus", "tester", "坏配置"));

        assertSame(before, registry.active());
        assertEquals(1, registry.auditTrail().size(), "失败的切换不入审计：审计只记已生效的动作");
    }

    // ------------------------------------------------------------------ 租户隔离

    @Test
    @DisplayName("租户分片：两个租户各有注册表，切 A 不影响 B")
    void tenantRegistriesAreIsolated(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Files.createDirectories(root.resolve("tenants/acme/scenes"));
        Files.writeString(root.resolve("tenants/acme/scenes/campus.json"),
                Files.readString(root.resolve("scenes/campus.json"))
                        .replace("\"name\": \"校园关系画像\"", "\"name\": \"园区关系画像\"")
                        .replace("\"version\": \"1.0.0\"", "\"version\": \"2.0.0\""));

        TenantSceneRegistry registries = new TenantSceneRegistry(new SceneConfigLoader(root), "campus");
        SceneRegistry def = registries.forTenant("default");
        SceneRegistry acme = registries.forTenant("acme");

        assertNotSame(def, acme, "不同租户必须是不同的注册表实例");
        assertEquals("1.0.0", def.active().version());
        assertEquals("2.0.0", acme.active().version());
        assertEquals("园区关系画像", acme.active().name());

        // 切 acme 到同一份配置的另一版本，default 必须纹丝不动
        Path acmeFile = root.resolve("tenants/acme/scenes/campus.json");
        Files.writeString(acmeFile, Files.readString(acmeFile)
                .replace("\"version\": \"2.0.0\"", "\"version\": \"2.1.0\""));
        acme.switchScene("campus", "tester", "租户内升级");

        assertEquals("2.1.0", acme.active().version());
        assertEquals("1.0.0", def.active().version(), "切 acme 不能改变 default 的生效版本");
        assertTrue(def.previous().isEmpty(), "default 不应因为 acme 的切换产生 previous");
    }

    @Test
    @DisplayName("租户分片：同一租户两次取到同一实例，未访问过的租户不建表")
    void sameTenantReturnsSameInstance() {
        TenantSceneRegistry registries = new TenantSceneRegistry(
                new SceneConfigLoader(engineRoot()), "campus");

        SceneRegistry first = registries.forTenant("acme");
        SceneRegistry again = registries.forTenant("acme");

        assertSame(first, again, "同一租户必须复用同一注册表，否则切换语义失效");
        assertEquals(List.of("acme"), List.copyOf(registries.tenants()));
        assertFalse(registries.tenants().contains("default"), "没访问过的租户不该被建表");
    }

    @Test
    @DisplayName("租户分片：非法租户 id 直接拒绝，不静默落到 default")
    void invalidTenantIsRejected() {
        TenantSceneRegistry registries = new TenantSceneRegistry(
                new SceneConfigLoader(engineRoot()), "campus");
        assertThrows(IllegalArgumentException.class, () -> registries.forTenant("Bad Tenants!"));
        assertTrue(registries.tenants().isEmpty(), "被拒的租户不能留下注册表");
    }

    @Test
    @DisplayName("租户分片：请求上下文决定 current() 取哪份注册表")
    void currentFollowsTenantContext() {
        TenantSceneRegistry registries = new TenantSceneRegistry(
                new SceneConfigLoader(engineRoot()), "campus");

        TenantContext.runAs("acme", () -> assertEquals("acme", registries.current().tenantId()));
        // 未设上下文时按 default：启动期没有请求头，这是正确语义
        TenantContext.clear();
        assertEquals(TenantContext.DEFAULT, registries.current().tenantId());
    }

    @Test
    @DisplayName("类型目录按租户缓存：切 default 不改变 acme 的目录实例")
    void catalogCacheIsPerTenant(@TempDir Path dir) throws IOException {
        Path root = copyEngine(dir);
        Files.createDirectories(root.resolve("tenants/acme/scenes"));
        Files.copy(root.resolve("scenes/campus.json"), root.resolve("tenants/acme/scenes/campus.json"));

        GraphSceneTypes types = new GraphSceneTypes(root.toString(), "campus");
        types.init();

        var defaultCatalog = TenantContext.callAs("default", types::catalog);
        var acmeCatalog = TenantContext.callAs("acme", types::catalog);
        assertEquals("campus", defaultCatalog.sceneId());
        assertEquals("campus", acmeCatalog.sceneId());

        // default 重载后，acme 的目录实例必须还是原来那份（租户缓存互不干扰）
        TenantContext.callAs("default", () -> {
            types.registryOrNull().switchScene("campus", "tester", "同内容重载");
            return null;
        });
        assertSame(acmeCatalog, types.catalogOfTenant("acme"), "acme 的目录不该被 default 的操作重建");
    }
}

package com.campus.graph.engine;

import java.util.List;

/**
 * 形式化的场景配置校验结论。
 *
 * <p>为什么要把结论做成对象，而不是只抛异常：加载路径需要"失败即中断"，
 * 运维与 CI 需要的是"这份配置有哪些问题、指纹是多少"——两者的用法不同。
 * 只留异常时，自检脚本只能靠解析异常消息字符串判断，消息一改就断；
 * 而且没人能回答"这份配置上次校验通过时是哪个字节版本"。
 *
 * <p>{@code configDigest} 是文件字节的 SHA-256，用途有两个：
 * <ol>
 *   <li>判断一次切换是不是真的换了内容（幂等判定的依据，见 {@link SceneRegistry}）；</li>
 *   <li>对账"线上跑的是不是仓库里这份配置"，不需要比对文件内容。</li>
 * </ol>
 *
 * <p>校验失败时 {@code configDigest} 为 null：读不出合法模型就没有可信的指纹，
 * 拿半份解析结果算出的哈希只会误导排查。
 */
public record SceneValidationReport(String tenantId, String sceneId, boolean passed,
                                    String configDigest, List<String> issues) {

    public SceneValidationReport {
        issues = issues == null ? List.of() : List.copyOf(issues);
    }

    /** 校验通过：结论里带模型指纹，供调用方与当前生效版本比对。 */
    public static SceneValidationReport passed(SceneModel model) {
        return new SceneValidationReport(model.tenantId(), model.sceneId(), true,
                model.configDigest(), List.of());
    }

    /** 校验失败：问题清单原样保留，不做截断以外的加工。 */
    public static SceneValidationReport failed(String tenantId, String sceneId, List<String> issues) {
        return new SceneValidationReport(tenantId, sceneId, false, null, issues);
    }

    /** 一行摘要，给命令行自检与日志用。 */
    public String summary() {
        if (passed) {
            return "PASS 租户=" + tenantId + " 场景=" + sceneId + " 指纹=" + shortDigest();
        }
        return "FAIL 租户=" + tenantId + " 场景=" + sceneId + " 问题数=" + issues.size();
    }

    /** 指纹前 12 位：够区分版本，又不会让日志一行塞满 64 个字符。 */
    public String shortDigest() {
        return configDigest == null || configDigest.length() <= 12 ? configDigest : configDigest.substring(0, 12);
    }
}

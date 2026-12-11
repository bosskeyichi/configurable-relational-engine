package com.campus.graph.engine;

/**
 * 场景配置加载/切换失败。
 *
 * <p>单独建异常类型而不复用 BizException：加载失败属于"配置问题"，
 * 调用方（运维、CI 自检）需要拿到完整错误清单，而不是一条被裁剪过的业务错误。
 * 错误清单保留前 20 条，避免一份坏配置刷屏。
 */
public class SceneConfigException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final java.util.List<String> issues;

    public SceneConfigException(String message) {
        this(message, java.util.List.of());
    }

    public SceneConfigException(String message, java.util.List<String> issues) {
        super(issues.isEmpty() ? message : message + "：" + String.join("; ", issues));
        this.issues = java.util.List.copyOf(issues);
    }

    public java.util.List<String> issues() {
        return issues;
    }
}

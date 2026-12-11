package com.campus.graph.engine;

/**
 * effect 求值失败。
 *
 * <p>带 eventType 与 effectIndex：一条事件可能配了十几条 effect，
 * 只报"字段缺失"等于让排查者把整条事件对着配置逐条数。
 */
public class SceneEffectException extends SceneConfigException {

    private static final long serialVersionUID = 1L;

    private final String eventType;
    private final int effectIndex;
    private final String path;

    public SceneEffectException(String eventType, int effectIndex, String path, String reason) {
        super("事件 " + eventType + " 第 " + effectIndex + " 条作用求值失败："
                + (path == null ? "" : path + " ") + reason);
        this.eventType = eventType;
        this.effectIndex = effectIndex;
        this.path = path;
    }

    public String eventType() {
        return eventType;
    }

    public int effectIndex() {
        return effectIndex;
    }

    public String path() {
        return path;
    }
}

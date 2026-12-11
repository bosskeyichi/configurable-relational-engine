package com.campus.graph.position;

import com.campus.graph.engine.SceneModel;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 位置源与场景配置的接线检查。
 *
 * <p>为什么要单独校验：位置源产出的载荷是靠 {@link PositionReportBridge} 拼的，
 * 字段名与场景配置 eventTypes[].payload 的声明是两处独立维护的文本。
 * 改了一边忘了另一边，运行期只会表现为"图里少了几个属性"，很难联想到配置。
 * 启动时对一遍字段集合，成本极低。
 */
public final class PositionSceneBinding {

    private PositionSceneBinding() {
    }

    /**
     * 校验场景是否接得住位置上报。
     *
     * @throws IllegalStateException 场景没声明事件，或载荷字段对不上
     */
    public static void verify(SceneModel scene) {
        if (scene == null) {
            throw new IllegalArgumentException("场景模型不能为空");
        }
        SceneModel.EventTypeDef event = scene.eventByKey(PositionReportBridge.EVENT_KEY)
                .orElseThrow(() -> new IllegalStateException("场景 " + scene.sceneId()
                        + " 未声明 " + PositionReportBridge.EVENT_KEY + " 事件，位置源无处落地"));
        Set<String> declared = event.payloadFields();
        Set<String> missing = new LinkedHashSet<>(PositionReportBridge.payloadFieldNames());
        missing.removeAll(declared);
        if (!missing.isEmpty()) {
            throw new IllegalStateException("场景 " + scene.sceneId() + " 的 "
                    + PositionReportBridge.EVENT_KEY + " 缺少载荷字段：" + missing);
        }
    }

    /** 场景是否能接位置上报，只判断不抛异常。 */
    public static boolean supports(SceneModel scene) {
        try {
            verify(scene);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}

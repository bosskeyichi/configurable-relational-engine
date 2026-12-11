package com.campus.graph.position;

import com.campus.graph.dao.GraphStore;
import com.campus.graph.engine.GraphSceneTypes;
import com.campus.graph.engine.SceneEffectExecutor;
import com.campus.graph.engine.SceneModel;
import com.campus.graph.engine.SceneRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

/**
 * 把位置上报分派给场景事件执行器。
 *
 * <p>执行器与场景模型绑定，场景热切换后旧执行器解释的是旧配置，
 * 因此这里按当前 {@link SceneModel} 惰性重建：切换后第一次上报发现引用变了就重造一个。
 *
 * <p>当前场景没声明 POSITION_REPORT 时只记 DEBUG 并丢弃，不抛异常。
 * 位置流是高频的，一个没接位置源的场景（如 campus）不该因为收到位置数据就把日志刷满。
 */
public class ExecutorPositionDispatcher implements PositionEventDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ExecutorPositionDispatcher.class);

    private final GraphSceneTypes sceneTypes;
    private final GraphStore graphStore;
    /** 跨执行器重建复用：场景切换后重建执行器，若缓存跟着丢，切换窗口内的重复上报会重复写图 */
    private final SceneEffectExecutor.FastPathCache fastPath;

    private volatile SceneEffectExecutor executor;
    private volatile SceneModel executorScene;

    public ExecutorPositionDispatcher(GraphSceneTypes sceneTypes, GraphStore graphStore) {
        this(sceneTypes, graphStore, new SceneEffectExecutor.FastPathCache());
    }

    public ExecutorPositionDispatcher(GraphSceneTypes sceneTypes, GraphStore graphStore,
                                      SceneEffectExecutor.FastPathCache fastPath) {
        this.sceneTypes = sceneTypes;
        this.graphStore = graphStore;
        this.fastPath = fastPath == null ? new SceneEffectExecutor.FastPathCache() : fastPath;
    }

    @Override
    public void dispatch(String eventTypeKey, Map<String, Object> payload) {
        SceneModel scene = sceneTypes == null ? null : sceneTypes.sceneOrNull();
        if (scene == null) {
            log.debug("未加载场景配置，丢弃位置事件 {}", eventTypeKey);
            return;
        }
        if (scene.eventByKey(eventTypeKey).isEmpty()) {
            log.debug("场景 {} 未声明 {}，丢弃该条位置数据", scene.sceneId(), eventTypeKey);
            return;
        }
        currentExecutor(scene).execute(eventTypeKey, payload);
    }

    private SceneEffectExecutor currentExecutor(SceneModel scene) {
        SceneEffectExecutor current = executor;
        if (current != null && executorScene == scene) {
            return current;
        }
        synchronized (this) {
            if (executor == null || executorScene != scene) {
                executor = new SceneEffectExecutor(scene, graphStore, null, fastPath, null);
                executorScene = scene;
            }
            return executor;
        }
    }

    /** 当前是否接得上位置上报，供状态接口使用。 */
    public boolean bound() {
        SceneModel scene = sceneTypes == null ? null : sceneTypes.sceneOrNull();
        return scene != null && scene.eventByKey(PositionReportBridge.EVENT_KEY).isPresent();
    }

    /** 供测试与诊断读取当前执行器绑定的场景 id。 */
    public String boundSceneId() {
        SceneRegistry registry = sceneTypes == null ? null : sceneTypes.registryOrNull();
        if (registry == null) {
            return null;
        }
        return registry.active().sceneId();
    }
}

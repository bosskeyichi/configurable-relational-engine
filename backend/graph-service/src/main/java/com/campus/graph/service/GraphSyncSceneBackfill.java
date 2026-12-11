package com.campus.graph.service;

import com.campus.graph.dao.GraphResultDao;
import com.campus.graph.domain.GraphTypeCatalog;
import com.campus.graph.domain.GraphTypeRef;
import com.campus.graph.engine.GraphSceneTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 回填 {@code graph_sync_log.scene_id}（第五轮 K-04 确认的迁移动作）。
 *
 * <p>为什么不按行猜场景：场景配置加载期强制跨场景图标签不撞车（见 SceneConfigLoader 的 clash 校验），
 * 因此"标签 -> 场景"是唯一确定的映射，按它回填得到的是精确值，不是推断值。
 * 原来靠 {@code node_type + source} 推断时，面板必须标"推断值"——让排障的人把一个
 * 看起来精确的猜测当事实，比不显示更糟。
 *
 * <p>为什么放在启动期：迁移只补 NULL 行，幂等，可重复执行；没有历史数据时是一条
 * 在几十毫秒内返回的 UPDATE。若后续行数很大，再改成显式运维触发（设计 §5 K-07 已记录这类取舍）。
 */
@Component
public class GraphSyncSceneBackfill implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(GraphSyncSceneBackfill.class);

    private final GraphResultDao resultDao;
    private final GraphSceneTypes sceneTypes;

    public GraphSyncSceneBackfill(GraphResultDao resultDao, GraphSceneTypes sceneTypes) {
        this.resultDao = resultDao;
        this.sceneTypes = sceneTypes;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            int updated = backfill();
            if (updated > 0) {
                log.info("graph_sync_log.scene_id 回填完成，更新 {} 行", updated);
            }
        } catch (Exception e) {
            // 迁移失败不能拦住服务启动：这一列只影响审计筛选精度，不影响写图
            log.warn("graph_sync_log.scene_id 回填失败，审计按场景筛选将只覆盖新写入的数据：{}", e.getMessage());
        }
    }

    /** 供测试直接调用；返回值是实际更新条数。幂等：只补 scene_id 为空的行。 */
    public int backfill() {
        GraphTypeCatalog catalog = sceneTypes == null ? GraphTypeCatalog.ofEnums() : sceneTypes.catalog();
        Map<String, String> labelToScene = new LinkedHashMap<>();
        for (GraphTypeRef type : catalog.types()) {
            labelToScene.put(type.getLabel(), catalog.sceneId());
        }
        return resultDao.backfillSyncSceneIds(labelToScene);
    }
}

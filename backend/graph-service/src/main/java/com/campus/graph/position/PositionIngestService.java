package com.campus.graph.position;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 位置取数与上报的服务入口：拉一批、转载荷、交给分派口。
 *
 * <p>位置源实例由配置在构造时装配一次并长期持有：模拟源要维持游标（tick），
 * 每次请求新建会让轨迹永远停在第 0 批。
 *
 * <p>取数失败不在本层吞掉：返回空列表是位置源的约定，装配失败在构造期就抛了，
 * 留到这里再吞掉只会让"为什么一直没数据"变成悬案。
 */
public class PositionIngestService {

    private static final Logger log = LoggerFactory.getLogger(PositionIngestService.class);

    private final PositionSource source;
    private final PositionReportBridge bridge;

    public PositionIngestService(PositionSource source, PositionReportBridge bridge) {
        if (source == null) {
            throw new IllegalArgumentException("位置源不能为空");
        }
        if (bridge == null) {
            throw new IllegalArgumentException("上报桥接不能为空");
        }
        this.source = source;
        this.bridge = bridge;
    }

    public String sourceKind() {
        return source.kind();
    }

    public boolean available() {
        return source.available();
    }

    /** 拉一批并全部上报，返回实际处理过的载荷。 */
    public List<Map<String, Object>> pollOnce(int batchSize) {
        List<PositionFix> fixes = source.poll(batchSize);
        if (fixes == null || fixes.isEmpty()) {
            log.debug("位置源 {} 本次无新数据", source.kind());
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>(fixes.size());
        for (PositionFix fix : fixes) {
            out.add(bridge.report(fix));
        }
        return out;
    }
}

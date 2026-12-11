package com.campus.graph.support;

import com.campus.graph.common.OptionalPersistenceException;
import com.campus.graph.dao.GraphResultDao;
import com.campus.graph.domain.AlgoResultRow;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 测试替身：不连数据库的 {@link GraphResultDao}。
 *
 * <p>为什么不用 Mockito：本机 JDK 23 下 byte-buddy 尚不支持，mock 会直接抛异常；
 * 手写 Fake 反而更稳、可读性更好，而且能断言"写了几次审计"。
 */
public class FakeGraphResultDao extends GraphResultDao {

    private final Map<String, List<AlgoResultRow>> latestByAlgo = new LinkedHashMap<>();
    private final List<Map<String, Object>> communities = new ArrayList<>();
    private final List<String> syncLogs = new ArrayList<>();

    public FakeGraphResultDao() {
        super(new JdbcTemplate());
    }

    public FakeGraphResultDao putLatest(String algoType, List<AlgoResultRow> rows) {
        latestByAlgo.put(algoType, rows);
        return this;
    }

    public FakeGraphResultDao putCommunities(List<Map<String, Object>> rows) {
        communities.clear();
        communities.addAll(rows);
        return this;
    }

    public List<String> syncLogs() {
        return syncLogs;
    }

    public int syncLogCount() {
        return syncLogs.size();
    }

    @Override
    public int replaceAlgoResult(String algoType, LocalDate bizDate, List<AlgoResultRow> rows) {
        latestByAlgo.put(algoType, new ArrayList<>(rows));
        return rows.size();
    }

    @Override
    public List<AlgoResultRow> latest(String algoType, String targetType, int limit) {
        List<AlgoResultRow> rows = latestByAlgo.getOrDefault(algoType, List.of());
        return rows.size() > limit ? rows.subList(0, limit) : rows;
    }

    @Override
    public List<AlgoResultRow> latestLpa() {
        return latest("LPA", "STUDENT", 100000);
    }

    @Override
    public List<AlgoResultRow> latestWcc() {
        return latest("WCC", "STUDENT", 100000);
    }

    @Override
    public int replaceCommunityLabel(LocalDate bizDate, List<Map<String, Object>> rows) {
        communities.clear();
        communities.addAll(rows);
        return rows.size();
    }

    @Override
    public List<Map<String, Object>> latestCommunities() {
        return new ArrayList<>(communities);
    }

    @Override
    public void logSync(String op, String nodeType, Long nodeId, int edgeCount, String source,
                        boolean success, String error) {
        syncLogs.add(op + "|" + nodeType + "|" + nodeId + "|" + edgeCount + "|" + source + "|" + success
                + "|" + (error == null ? "" : error));
    }

    /**
     * 带场景的重载也要覆写：同步链路现在走八参版本，只覆写七参版本会让替身被绕过，
     * 断言"写了几次审计"就会永远拿到 0——一个不报错却测不到东西的假绿。
     */
    @Override
    public void logSync(String op, String nodeType, Long nodeId, int edgeCount, String source,
                        String sceneId, boolean success, String error) {
        syncLogs.add(op + "|" + nodeType + "|" + nodeId + "|" + edgeCount + "|" + source + "|" + success
                + "|" + (error == null ? "" : error));
    }

    @Override
    public boolean available() {
        return true;
    }
}

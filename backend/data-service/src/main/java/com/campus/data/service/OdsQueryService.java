package com.campus.data.service;

import com.campus.common.api.ErrorCode;
import com.campus.common.api.PageResult;
import com.campus.common.exception.BizException;
import com.campus.data.mapper.DataCatalogMapper;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 多源数据接入查询（ODS 层）。
 *
 * <p>表名必须命中 {@link DataCatalogMapper#KNOWN_TABLES}，否则 10001：
 * COUNT 与分页 SQL 无法用占位符传表名，白名单是防注入的唯一手段。
 */
@Service
public class OdsQueryService {

    private final DataCatalogMapper catalogMapper;

    public OdsQueryService(DataCatalogMapper catalogMapper) {
        this.catalogMapper = catalogMapper;
    }

    public Map<String, Long> rowCounts(List<String> tables) {
        Map<String, Long> result = new LinkedHashMap<>();
        for (String table : tables) {
            requireKnown(table);
            result.put(table, catalogMapper.countRows(table));
        }
        return result;
    }

    public PageResult<Map<String, Object>> latestConsume(long page, long size) {
        long offset = (page - 1) * size;
        List<Map<String, Object>> rows = catalogMapper.latestConsume(offset, size);
        long total = catalogMapper.countRows("ods_consume");
        return PageResult.of(rows, total, page, size);
    }

    public PageResult<Map<String, Object>> consumeByStudent(long studentId, long page, long size) {
        long offset = (page - 1) * size;
        List<Map<String, Object>> rows = catalogMapper.consumeByStudent(studentId, offset, size);
        long total = catalogMapper.countConsumeByStudent(studentId);
        return PageResult.of(rows, total, page, size);
    }

    public PageResult<Map<String, Object>> studentsByClass(long classId, long page, long size) {
        long offset = (page - 1) * size;
        List<Map<String, Object>> rows = catalogMapper.studentsByClass(classId, offset, size);
        long total = catalogMapper.countStudentsByClass(classId);
        return PageResult.of(rows, total, page, size);
    }

    private void requireKnown(String table) {
        if (table == null || !DataCatalogMapper.KNOWN_TABLES.contains(table)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不支持查询的表：" + table);
        }
    }
}

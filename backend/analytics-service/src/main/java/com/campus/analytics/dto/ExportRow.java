package com.campus.analytics.dto;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 导出的通用行模型。
 * 四类报表字段差异大，用「列顺序 + 单元格值」表达比四个强类型实体更省事，
 * 也便于 Excel/PDF 两个渲染器复用同一份数据。
 */
public class ExportRow {

    private final Map<String, Object> cells = new LinkedHashMap<>();

    public ExportRow put(String column, Object value) {
        cells.put(column, value);
        return this;
    }

    public Map<String, Object> getCells() {
        return cells;
    }
}

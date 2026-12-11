package com.campus.data.dto;

import java.util.List;

/** 数据字典项（API 契约 §3.5）：供 ai-service 注入 NL2SQL 提示词。 */
public class DictTableVO {

    private String schema;
    private String table;
    private String comment;
    private List<ColumnVO> columns;

    public DictTableVO() {
    }

    public DictTableVO(String schema, String table, String comment, List<ColumnVO> columns) {
        this.schema = schema;
        this.table = table;
        this.comment = comment;
        this.columns = columns;
    }

    public String getSchema() { return schema; }
    public void setSchema(String schema) { this.schema = schema; }
    public String getTable() { return table; }
    public void setTable(String table) { this.table = table; }
    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }
    public List<ColumnVO> getColumns() { return columns; }
    public void setColumns(List<ColumnVO> columns) { this.columns = columns; }

    /** 列定义。 */
    public static class ColumnVO {
        private String name;
        private String type;
        private String comment;

        public ColumnVO() {
        }

        public ColumnVO(String name, String type, String comment) {
            this.name = name;
            this.type = type;
            this.comment = comment;
        }

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getComment() { return comment; }
        public void setComment(String comment) { this.comment = comment; }
    }
}

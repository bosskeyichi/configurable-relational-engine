package com.campus.ai.nl2sql;

import com.campus.ai.config.AiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * NL2SQL 的 L4 执行层（ADR-10 第四层）：超时 + 行数上限 + <b>只读连接</b>。
 *
 * <p>三重限制同时生效：</p>
 * <ol>
 *   <li><b>只读账号</b>：使用 {@code readOnlyJdbcTemplate}（独立 DataSource，账号仅 GRANT SELECT ON 8 视图）；</li>
 *   <li><b>超时</b>：{@code Statement.setQueryTimeout(sqlTimeoutMs/1000)}，配合 MySQL {@code max_execution_time}；</li>
 *   <li><b>行数</b>：{@link SqlGuard#applyLimit} 已强制 LIMIT ≤1000，执行侧再 {@code setMaxRows} 兜底。</li>
 * </ol>
 *
 * <p>开发/演示档（H2）无法真正做权限隔离，故以「只读连接 + 白名单」双保险，
 * 生产切换 MySQL 时必须用仅 SELECT 的账号（README 有建号脚本）。</p>
 */
@Component
public class ReadOnlySqlExecutor {

    private static final Logger log = LoggerFactory.getLogger(ReadOnlySqlExecutor.class);

    private final JdbcTemplate readOnlyJdbc;
    private final AiProperties props;

    public ReadOnlySqlExecutor(@Qualifier("readOnlyJdbcTemplate") JdbcTemplate readOnlyJdbc, AiProperties props) {
        this.readOnlyJdbc = readOnlyJdbc;
        this.props = props;
    }

    /** 执行结果：列名 + 行数据 + 耗时 + 是否被截断。 */
    public QueryResult execute(String sql, int maxRows) {
        int limit = Math.min(maxRows <= 0 ? props.getSqlDefaultRows() : maxRows, props.getSqlMaxRows());
        long start = System.currentTimeMillis();
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> columns = new ArrayList<>();
        boolean truncated = false;
        try {
            final boolean[] truncatedHolder = {false};
            readOnlyJdbc.query(con -> {
                var ps = con.prepareStatement(sql);
                ps.setQueryTimeout(Math.max(1, props.getSqlTimeoutMs() / 1000));
                ps.setMaxRows(limit + 1);   // 多取 1 行用于判断是否被截断
                return ps;
            }, rs -> {
                if (columns.isEmpty()) {
                    var md = rs.getMetaData();
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        columns.add(md.getColumnLabel(i));
                    }
                }
                if (rows.size() >= limit) {
                    truncatedHolder[0] = true;
                    return;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= columns.size(); i++) {
                    Object v = rs.getObject(i);
                    if (v instanceof Timestamp ts) {
                        v = ts.toLocalDateTime().toString().replace('T', ' ');
                    } else if (v instanceof java.math.BigDecimal bd) {
                        v = bd.toPlainString();
                    }
                    row.put(columns.get(i - 1), v);
                }
                rows.add(row);
            });
            truncated = truncatedHolder[0];
        } catch (Exception e) {
            if (e.getMessage() != null && (e.getMessage().contains("timeout") || e.getMessage().contains("Timeout"))) {
                throw new SqlRejectedException("L4", "执行超时（" + props.getSqlTimeoutMs() + "ms）");
            }
            throw new SqlRejectedException("L4", "执行失败: " + diagnose(e, sql));
        }
        long execMs = System.currentTimeMillis() - start;
        return new QueryResult(columns, rows, execMs, truncated);
    }

    /**
     * 从异常链里挖出数据库给的真实诊断。
     *
     * <h3>为什么不能只用 e.getMessage()</h3>
     * JdbcTemplate 走 {@code PreparedStatementCreator} 重载时，translateException 拿不到 SQL 文本，
     * 于是 Spring 的 BadSqlGrammarException 拼出来的消息是 {@code bad SQL grammar []}——
     * 方括号里是空串，而不是出错的 SQL。这条消息被回喂给模型做自我修正时，
     * 模型既看不到 PG 的真实原因（42703 列不存在 / 42883 类型不匹配），也看不到自己写了什么，
     * 只能瞎改，于是同一个问句反复失败。诊断信息在这一层丢了，下游再怎么重试也补不回来。
     *
     * <h3>为什么遍历 cause 链</h3>
     * 原始 SQLException 通常被 Spring 包了 2-3 层。SQLState 与 position 只在最内层的
     * PSQLException 上，逐层找 {@code SQLException} 才能取到。
     *
     * @param e   捕获到的异常（可能是 Spring 包装后的）
     * @param sql 本次执行的 SQL；一并带进消息，让调用方与模型都能看到出错语句
     * @return 含 SQLState、数据库原文与 SQL 片段的单行诊断
     */
    static String diagnose(Throwable e, String sql) {
        String state = null;
        String dbMessage = null;
        String detail = null;
        String hint = null;
        Integer position = null;
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException se) {
                if (state == null) {
                    state = se.getSQLState();
                }
                if (dbMessage == null && se.getMessage() != null && !se.getMessage().isBlank()) {
                    dbMessage = se.getMessage();
                }
                // PG 驱动的 PSQLException 带结构化字段；用反射取，避免为此引入编译期对驱动类的依赖
                if (detail == null || hint == null || position == null) {
                    try {
                        java.lang.reflect.Method m = t.getClass().getMethod("getServerErrorMessage");
                        Object srv = m.invoke(t);
                        if (srv != null) {
                            if (dbMessage == null) {
                                java.lang.reflect.Method gm = srv.getClass().getMethod("getMessage");
                                Object v = gm.invoke(srv);
                                dbMessage = v == null ? null : String.valueOf(v);
                            }
                            if (detail == null) {
                                java.lang.reflect.Method gm = srv.getClass().getMethod("getDetail");
                                Object v = gm.invoke(srv);
                                detail = v == null ? null : String.valueOf(v);
                            }
                            if (hint == null) {
                                java.lang.reflect.Method gm = srv.getClass().getMethod("getHint");
                                Object v = gm.invoke(srv);
                                hint = v == null ? null : String.valueOf(v);
                            }
                            if (position == null) {
                                java.lang.reflect.Method gm = srv.getClass().getMethod("getPosition");
                                Object v = gm.invoke(srv);
                                position = v == null ? null : (Integer) v;
                            }
                        }
                    } catch (ReflectiveOperationException ignored) {
                        // 非 PG 驱动或字段不存在：不影响主诊断
                    }
                }
                if (t.getCause() == null) {
                    break;
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("SQLState=").append(state == null ? "未知" : state);
        sb.append(" | 数据库原文=").append(dbMessage == null ? "（驱动未提供）" : dbMessage);
        if (detail != null && !detail.isBlank()) {
            sb.append(" | 详情=").append(detail);
        }
        if (hint != null && !hint.isBlank()) {
            sb.append(" | 建议=").append(hint);
        }
        if (position != null && position > 0) {
            sb.append(" | 出错位置=").append(position);
        }
        sb.append(" | SQL=").append(sql == null ? "（无）"
                : (sql.length() <= 300 ? sql : sql.substring(0, 300) + "…"));
        return sb.toString();
    }

    /** L4 拒绝（60003 超时 / 60002 其它）。 */
    public static class SqlRejectedException extends RuntimeException {
        private final String layer;
        private final String reason;
        private final boolean timeout;

        public SqlRejectedException(String layer, String reason) {
            super(layer + " 拒绝: " + reason);
            this.layer = layer;
            this.reason = reason;
            this.timeout = reason.contains("超时");
        }

        public String getLayer() {
            return layer;
        }

        public String getReason() {
            return reason;
        }

        public boolean isTimeout() {
            return timeout;
        }
    }

    /** 查询结果。 */
    public static class QueryResult {
        private final List<String> columns;
        private final List<Map<String, Object>> rows;
        private final long execMs;
        private final boolean truncated;

        public QueryResult(List<String> columns, List<Map<String, Object>> rows, long execMs, boolean truncated) {
            this.columns = columns;
            this.rows = rows;
            this.execMs = execMs;
            this.truncated = truncated;
        }

        public List<String> getColumns() {
            return columns;
        }

        public List<Map<String, Object>> getRows() {
            return rows;
        }

        public long getExecMs() {
            return execMs;
        }

        public boolean isTruncated() {
            return truncated;
        }

        /** 前端表格用的二维数组（API 契约 §6.1 的 rows 是数组的数组）。 */
        public List<List<Object>> rowsAsArrays() {
            List<List<Object>> out = new ArrayList<>(rows.size());
            for (Map<String, Object> r : rows) {
                List<Object> arr = new ArrayList<>(columns.size());
                for (String c : columns) {
                    arr.add(r.get(c));
                }
                out.add(arr);
            }
            return out;
        }

        public LocalDateTime now() {
            return LocalDateTime.now();
        }
    }
}

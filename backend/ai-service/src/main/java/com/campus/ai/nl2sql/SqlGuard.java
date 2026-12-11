package com.campus.ai.nl2sql;

import com.campus.ai.config.AiProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * NL2SQL 四层安全校验（ADR-10 / 项目负责人确认 Q-K2 <b>安全红线</b>）。
 *
 * <p>四层依次执行，任一失败立即拒绝并返回 {@code 60002}（L4 执行超时返回 {@code 60003}）：</p>
 *
 * <table border="1">
 *   <tr><th>层</th><th>规则</th><th>失败码</th></tr>
 *   <tr><td>L1 词法</td><td>必须 SELECT 开头；禁分号 / 注释；禁 INSERT UPDATE DELETE DROP ALTER TRUNCATE CREATE GRANT REVOKE LOAD OUTFILE 等</td><td>60002</td></tr>
 *   <tr><td>L2 表白名单</td><td>FROM / JOIN 后的表名必须属于 8 个只读视图；禁 campus_auth.*、sys_user、*_log</td><td>60002</td></tr>
 *   <tr><td>L3 结构</td><td>单语句；禁 UNION / CTE；子查询嵌套 &le;2 层</td><td>60002</td></tr>
 *   <tr><td>L4 执行</td><td>statement_timeout=10s；LIMIT 强制 &le;1000；只读连接账号</td><td>60003</td></tr>
 * </table>
 *
 * <p>本类为纯逻辑实现，便于单元测试穷举攻击面；执行期限制（L4）由 {@link ReadOnlySqlExecutor} 落实。</p>
 */
@Component
public class SqlGuard {

    /** L1 禁止关键字（按词边界匹配，避免误伤列名如 created_at）。 */
    private static final List<String> FORBIDDEN_KEYWORDS = List.of(
            "INSERT", "UPDATE", "DELETE", "DROP", "ALTER", "TRUNCATE", "CREATE", "GRANT", "REVOKE",
            "LOAD_FILE", "OUTFILE", "DUMPFILE", "EXEC", "EXECUTE", "CALL", "MERGE", "REPLACE",
            "LOCK", "UNLOCK", "SHUTDOWN", "INTO", "HANDLER", "PROCEDURE", "FUNCTION", "TRIGGER");

    /**
     * L2 禁止出现的库/表片段（敏感表：密码表、登录日志）。
     *
     * <p>PostgreSQL 下 {@code campus_auth.sys_user} 的 schema 与库同名，片段匹配照旧生效；
     * 另外补 {@code pg_catalog}/{@code information_schema}——PG 的系统目录能从只读连接里
     * 读到全库表结构与权限，属于 MySQL 时代没有的越权面。</p>
     */
    private static final List<String> FORBIDDEN_SCHEMAS =
            List.of("campus_auth", "sys_user", "login_log", "pg_catalog", "information_schema", "pg_shadow", "pg_authid");

    /** FROM / JOIN 后紧跟的对象名（字母数字下划线点号）。 */
    private static final Pattern FROM_JOIN =
            Pattern.compile("(?:FROM|JOIN)\\s+([A-Za-z0-9_.]+)", Pattern.CASE_INSENSITIVE);

    private static final Pattern WORD_SPLIT = Pattern.compile("[^A-Za-z0-9_]+");

    private final AiProperties props;

    public SqlGuard(AiProperties props) {
        this.props = props;
    }

    /**
     * 执行四层校验中的 L1–L3，并在通过后补齐 LIMIT（L4 前置）。
     *
     * @throws SqlRejectedException 校验失败（携带拒绝层与原因，落 nl2sql_log）
     */
    public String validate(String rawSql) {
        if (rawSql == null || rawSql.isBlank()) {
            throw new SqlRejectedException("L1", "SQL 为空");
        }
        String sql = stripMarkdownFence(rawSql);
        // 归一化：去掉模型习惯性追加的结尾分号（单条语句的句末分号无风险），
        // 之后仍出现的任何分号都判定为「多语句」并拒绝 —— 语义等价于契约的「禁止分号」。
        sql = trimTrailingSemicolon(sql);
        String normalized = sql.replaceAll("\\s+", " ").trim();
        String upper = normalized.toUpperCase(Locale.ROOT);

        // ---------- L1 词法 ----------
        if (!upper.startsWith("SELECT")) {
            throw new SqlRejectedException("L1", "必须以 SELECT 开头");
        }
        if (normalized.contains(";")) {
            throw new SqlRejectedException("L1", "禁止分号与多语句");
        }
        if (normalized.contains("--") || normalized.contains("/*") || normalized.contains("#")) {
            throw new SqlRejectedException("L1", "禁止注释");
        }
        Set<String> words = new LinkedHashSet<>();
        for (String w : WORD_SPLIT.split(upper)) {
            if (!w.isEmpty()) {
                words.add(w);
            }
        }
        for (String kw : FORBIDDEN_KEYWORDS) {
            if (words.contains(kw)) {
                throw new SqlRejectedException("L1", "禁止关键字 " + kw);
            }
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        if (lower.contains("sleep(") || lower.contains("benchmark(") || lower.contains("load_file(")) {
            throw new SqlRejectedException("L1", "禁止耗时/文件函数");
        }

        // ---------- L2 表白名单 ----------
        Set<String> tables = new LinkedHashSet<>();
        Matcher m = FROM_JOIN.matcher(normalized);
        while (m.find()) {
            tables.add(m.group(1).toLowerCase(Locale.ROOT));
        }
        if (tables.isEmpty()) {
            throw new SqlRejectedException("L2", "未识别到 FROM/JOIN 对象");
        }
        Set<String> whitelist = new LinkedHashSet<>();
        props.getSqlWhitelistViews().forEach(v -> whitelist.add(v.toLowerCase(Locale.ROOT)));
        for (String t : tables) {
            String bare = t.contains(".") ? t.substring(t.lastIndexOf('.') + 1) : t;
            for (String bad : FORBIDDEN_SCHEMAS) {
                if (t.contains(bad) || bare.contains(bad)) {
                    throw new SqlRejectedException("L2", "禁止访问敏感对象 " + t);
                }
            }
            if (bare.endsWith("_log")) {
                throw new SqlRejectedException("L2", "禁止访问日志表 " + t);
            }
            if (!whitelist.contains(bare)) {
                throw new SqlRejectedException("L2", "表不在白名单: " + t);
            }
        }

        // ---------- L3 结构 ----------
        if (words.contains("UNION")) {
            throw new SqlRejectedException("L3", "禁止 UNION");
        }
        if (words.contains("WITH")) {
            throw new SqlRejectedException("L3", "禁止 CTE");
        }
        int d = depth(normalized);
        if (d > 2) {
            throw new SqlRejectedException("L3", "子查询嵌套超过 2 层（实际 " + d + " 层）");
        }

        return applyLimit(normalized);
    }

    /**
     * L4 前置：强制补/改 LIMIT，行数不得越过 {@code sqlMaxRows}（ADR-10 的 1000 行硬上限）。
     *
     * <p>方言：只输出 PostgreSQL 的 {@code LIMIT n OFFSET m}。MySQL 的 {@code LIMIT m, n}
     * 在 PG 上会直接语法错误——迁库后若继续透传，模型生成的每一条分页 SQL 都会 500。</p>
     */
    public String applyLimit(String sql) {
        int max = props.getSqlMaxRows();
        Matcher limitMatcher = Pattern.compile("LIMIT\\s+(\\d+)\\s*(?:,\\s*(\\d+))?", Pattern.CASE_INSENSITIVE).matcher(sql);
        if (limitMatcher.find()) {
            // 兼容模型仍写 MySQL 风格 LIMIT offset, count：解析出 offset 与 count 后统一改写成 PG 写法
            int offset = limitMatcher.group(2) == null ? 0 : Integer.parseInt(limitMatcher.group(1));
            int count = limitMatcher.group(2) == null
                    ? Integer.parseInt(limitMatcher.group(1)) : Integer.parseInt(limitMatcher.group(2));
            if (count <= max && limitMatcher.group(2) == null) {
                return sql;
            }
            int capped = Math.min(count, max);
            String replacement = offset > 0 ? ("LIMIT " + capped + " OFFSET " + offset) : ("LIMIT " + capped);
            return sql.substring(0, limitMatcher.start()) + replacement + sql.substring(limitMatcher.end());
        }
        return sql + " LIMIT " + max;
    }

    /** 括号嵌套深度（跳过字符串字面量内的括号）。 */
    public int depth(String sql) {
        int maxDepth = 0;
        int cur = 0;
        boolean inQuote = false;
        char quoteChar = ' ';
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (inQuote) {
                if (c == quoteChar) {
                    inQuote = false;
                }
                continue;
            }
            if (c == '\'' || c == '"') {
                inQuote = true;
                quoteChar = c;
            } else if (c == '(') {
                cur++;
                maxDepth = Math.max(maxDepth, cur);
            } else if (c == ')') {
                cur = Math.max(0, cur - 1);
            }
        }
        return maxDepth;
    }

    /** 去掉结尾的单个分号（含其后空白）；中间或重复分号仍会触发 L1 拒绝。 */
    private String trimTrailingSemicolon(String sql) {
        String s = sql.trim();
        while (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s;
    }

    /** 去掉模型偶尔包裹的 markdown 代码围栏。 */
    private String stripMarkdownFence(String raw) {
        String s = raw.trim();
        if (s.startsWith("~~~") || s.startsWith("```")) {
            int firstNl = s.indexOf('\n');
            if (firstNl > 0) {
                s = s.substring(firstNl + 1);
            }
            int fence = s.lastIndexOf("```");
            if (fence < 0) {
                fence = s.lastIndexOf("~~~");
            }
            if (fence >= 0) {
                s = s.substring(0, fence);
            }
        }
        return s.trim();
    }

    /** 校验失败的明细（落 nl2sql_log 的 reject_layer / reject_reason）。 */
    public static class SqlRejectedException extends RuntimeException {
        private final String layer;
        private final String reason;

        public SqlRejectedException(String layer, String reason) {
            super(layer + " 拒绝: " + reason);
            this.layer = layer;
            this.reason = reason;
        }

        public String getLayer() {
            return layer;
        }

        public String getReason() {
            return reason;
        }
    }

    /** 供测试/报告使用：返回全部禁止关键字。 */
    public static List<String> forbiddenKeywords() {
        return new ArrayList<>(FORBIDDEN_KEYWORDS);
    }
}

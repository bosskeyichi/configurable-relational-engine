package com.campus.ai.nlp;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 规则驱动的时间解析骨架（项目负责人确认 G-01）。
 *
 * <p>只覆盖七类高频表达，不引第三方 NLP 库：
 * 相对日、相对周、相对月、最近窗口、绝对日期、日期+时刻、时段词。
 * 全量实现（嵌套表达、歧义消解、跨句指代）是独立任务，见
 * {@code docs/第八轮GraphRAG落地方案.md} §1.6。
 *
 * <p><b>为什么宁可返回 CLARIFY 也不猜</b>：猜错的代价不是"少答一点"，
 * 而是给出一个看起来合理、实际答非所问的区间——用户看不出系统错在哪，
 * 只会认为功能不可用。
 *
 * <p>基准时刻由调用方传入，不读系统时钟：否则同一条用例跨天跑会变红，
 * 而这种红是测试环境的问题，不是代码的问题，排查成本高且没有收益。
 */
public final class RuleBasedTimeParser implements NaturalTimeParser {

    /** 时段词的小时边界，与文档 §1.4 的表逐字对齐。 */
    private static final List<String[]> PERIODS = List.of(
            new String[]{"凌晨", "0", "5"},
            new String[]{"早上", "6", "8"},
            new String[]{"上午", "9", "11"},
            new String[]{"中午", "12", "13"},
            new String[]{"下午", "14", "17"},
            new String[]{"晚上", "18", "23"});

    /** 指代词：文法上像时间，但指哪一段取决于上下文，必须问用户。 */
    private static final List<String> AMBIGUOUS = List.of("那天", "那次", "上次", "之前那次", "那阵子", "那时候");

    private static final Pattern ABS_DATE = Pattern.compile("(\\d{4})-(\\d{1,2})-(\\d{1,2})");
    private static final Pattern CN_DATE = Pattern.compile("(\\d{1,2})月(\\d{1,2})[日号]");

    /**
     * 带年份的中文日期：「2025年10月1日」。
     *
     * <p>必须排在 {@link #CN_DATE} 之前匹配。CN_DATE 只认「月日」，遇到
     * 「2025年10月1日」会用当前年份拼出 2026-10-01——用户写了年份却被忽略，
     * 而 status 仍是 RESOLVED、澄清为空，与日期区间被截成单日是同一种静默错误。
     */
    private static final Pattern CN_DATE_YEAR = Pattern.compile("(\\d{4})年(\\d{1,2})月(\\d{1,2})[日号]");

    /** 带年份的中文日期区间：「2025年10月1日到2025年10月31日」。 */
    private static final Pattern CN_RANGE_YEAR = Pattern.compile(
            "(\\d{4})年(\\d{1,2})月(\\d{1,2})[日号]\\s*(?:到|至|~|～|—|-{1,2})\\s*(\\d{4})年(\\d{1,2})月(\\d{1,2})[日号]");

    /** 区间的两个完整日期（中文写法）：「11月20日到11月25日」。 */
    private static final Pattern CN_RANGE = Pattern.compile(
            "(\\d{1,2})月(\\d{1,2})[日号]\\s*(?:到|至|~|～|—|-{1,2})\\s*(\\d{1,2})月(\\d{1,2})[日号]");

    /** 区间的两个完整日期（ISO 写法）：「2026-11-20 至 2026-11-25」。 */
    private static final Pattern ISO_RANGE = Pattern.compile(
            "(\\d{4})-(\\d{1,2})-(\\d{1,2})\\s*(?:到|至|~|～|—|-{1,2})\\s*(\\d{4})-(\\d{1,2})-(\\d{1,2})");

    /**
     * 区间连接词（用于识别"有连接词但日期不全"的残缺区间）。
     *
     * <p>只在两个完整日期都没匹配上时才用：单看连接词会与 ISO 日期里的
     * `-` 混淆（「2026-11-20」自身就含两个减号），
     * 所以先试完整匹配，再试残缺识别。
     */
    private static final Pattern RANGE_HINT = Pattern.compile("(?:到|至|~|～|—)");
    private static final Pattern RECENT = Pattern.compile("(?:最近|过去|近)\\s*([0-9一二三四五六七八九十两]+)\\s*(天|日|小时|钟头|周|个星期|月)");
    private static final Pattern HALF_HOUR = Pattern.compile("(?:最近|过去|近)\\s*半\\s*(?:个)?小时");
    private static final Pattern HOUR = Pattern.compile("([0-9一二三四五六七八九十两]{1,3})\\s*[点时](?:\\s*(半|\\d{1,2})\\s*分?)?");

    @Override
    public TimeParseResult parse(String text, Instant anchor, ZoneId zone) {
        if (text == null || text.isBlank() || anchor == null || zone == null) {
            return TimeParseResult.unsupported(text);
        }
        String s = text.trim();

        for (String word : AMBIGUOUS) {
            if (s.contains(word)) {
                return TimeParseResult.clarify(word, "AMBIGUOUS",
                        "「" + word + "」指哪一段时间？请给出具体日期或时长，例如「11月20日」或「最近3天」。");
            }
        }

        TimeParseResult recent = parseRecent(s, anchor);
        if (recent != null) {
            return recent;
        }
        TimeParseResult month = parseMonth(s, anchor, zone);
        if (month != null) {
            return month;
        }
        TimeParseResult week = parseWeek(s, anchor, zone);
        if (week != null) {
            return week;
        }
        // 区间先于单日：否则「11月20日到11月25日」会被单日分支截成 11-20 一天。
        TimeParseResult range = parseRange(s, anchor, zone);
        if (range != null) {
            return range;
        }
        TimeParseResult abs = parseAbsolute(s, anchor, zone);
        if (abs != null) {
            return abs;
        }
        TimeParseResult day = parseRelativeDay(s, anchor, zone);
        if (day != null) {
            return day;
        }
        TimeParseResult period = parsePeriodOnly(s, anchor, zone);
        if (period != null) {
            return period;
        }
        return TimeParseResult.unsupported(s);
    }

    // ---------------------------------------------------------------- 最近窗口

    private TimeParseResult parseRecent(String s, Instant anchor) {
        if (HALF_HOUR.matcher(s).find()) {
            return TimeParseResult.resolved(anchor.minus(Duration.ofMinutes(30)), anchor, "近半小时", "REL_RECENT");
        }
        Matcher m = RECENT.matcher(s);
        if (!m.find()) {
            return null;
        }
        int n = chineseNumber(m.group(1));
        if (n <= 0) {
            return null;
        }
        Duration d = switch (m.group(2)) {
            case "天", "日" -> Duration.ofDays(n);
            case "小时", "钟头" -> Duration.ofHours(n);
            case "周", "个星期" -> Duration.ofDays(7L * n);
            default -> Duration.ofDays(30L * n);
        };
        return TimeParseResult.resolved(anchor.minus(d), anchor, m.group(), "REL_RECENT");
    }

    // ---------------------------------------------------------------- 月

    private TimeParseResult parseMonth(String s, Instant anchor, ZoneId zone) {
        LocalDate today = LocalDate.ofInstant(anchor, zone);
        if (s.contains("上个月") || s.contains("上月")) {
            LocalDate first = today.minusMonths(1).withDayOfMonth(1);
            return TimeParseResult.resolved(startOfDay(first, zone),
                    endOfDay(first.with(TemporalAdjusters.lastDayOfMonth()), zone), "上个月", "REL_MONTH");
        }
        if (s.contains("本月") || s.contains("这个月") || s.contains("这月")) {
            LocalDate first = today.withDayOfMonth(1);
            return TimeParseResult.resolved(startOfDay(first, zone),
                    endOfDay(first.with(TemporalAdjusters.lastDayOfMonth()), zone), "本月", "REL_MONTH");
        }
        return null;
    }

    // ---------------------------------------------------------------- 周

    private TimeParseResult parseWeek(String s, Instant anchor, ZoneId zone) {
        boolean lastWeek = s.contains("上周") || s.contains("上星期");
        boolean thisWeek = s.contains("这周") || s.contains("本周") || s.contains("这个星期");
        if (!lastWeek && !thisWeek) {
            return null;
        }
        LocalDate today = LocalDate.ofInstant(anchor, zone);
        LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate weekStart = lastWeek ? monday.minusWeeks(1) : monday;
        DayOfWeek dow = weekdayIn(s);
        if (dow == null) {
            return TimeParseResult.resolved(startOfDay(weekStart, zone),
                    endOfDay(weekStart.plusDays(6), zone), lastWeek ? "上周" : "这周", "REL_WEEK");
        }
        LocalDate day = weekStart.with(TemporalAdjusters.nextOrSame(dow));
        // 必须走 withOptionalTime：用户写"上周三下午三点"时，只说日期会把时刻整个丢掉，
        // 而丢掉之后返回的还是合法区间——这种"少算了"比报错更难发现
        return withOptionalTime(s, day, zone, "REL_WEEK", (lastWeek ? "上周" : "这周") + weekdayName(dow));
    }

    private static DayOfWeek weekdayIn(String s) {
        String[] names = {"一", "二", "三", "四", "五", "六", "日"};
        for (int i = 0; i < names.length; i++) {
            if (s.contains("周" + names[i]) || s.contains("星期" + names[i])) {
                return DayOfWeek.of(i + 1);
            }
        }
        if (s.contains("周天") || s.contains("星期天")) {
            return DayOfWeek.SUNDAY;
        }
        return null;
    }

    private static String weekdayName(DayOfWeek dow) {
        return "周" + "一二三四五六日".charAt(dow.getValue() - 1);
    }

    // ---------------------------------------------------------------- 绝对日期

    /**
     * 日期区间：「11月20日到11月25日」「2026-11-20至2026-11-25」「11月20日-11月25日」。
     *
     * <h3>为什么必须单独一个分支，不能靠 parseAbsolute 自己处理</h3>
     * parseAbsolute 对日期正则各 `find()` 一次，取第一个匹配就返回单日。
     * 面对「11月20日到11月25日」它返回的是 11-20 一整天——区间被静默截成单日，
     * 而 mode 仍是 RESOLVED、澄清为空，用户看不出只查了一天。
     * 这比返回澄清更糟：猜错了却装作正常。
     *
     * <h3>为什么区间不完整时必须 CLARIFY</h3>
     * 只解析出一端（「11月20日到」）或两端都解析不出来时，退回单日等于又一次静默截断。
     * 这里明确交回澄清，让用户补全，与 {@link TimeParseResult} 的三态口径一致。
     *
     * @return 有连接词时返回区间结果或澄清；没有连接词返回 null 交给后续分支
     */
    private TimeParseResult parseRange(String s, Instant anchor, ZoneId zone) {
        // 带年份的中文写法必须先试：CN_RANGE 会从「2025年10月1日」里只吃到「10月1日」，
        // 年份被丢掉后拼成当年的区间，用户写了年份却查错年。
        Matcher cny = CN_RANGE_YEAR.matcher(s);
        if (cny.find()) {
            return range(cny.group(),
                    LocalDate.of(Integer.parseInt(cny.group(1)), Integer.parseInt(cny.group(2)),
                            Integer.parseInt(cny.group(3))),
                    LocalDate.of(Integer.parseInt(cny.group(4)), Integer.parseInt(cny.group(5)),
                            Integer.parseInt(cny.group(6))), zone);
        }
        Matcher cn = CN_RANGE.matcher(s);
        if (cn.find()) {
            return range(cn.group(), LocalDate.of(y(anchor, zone), Integer.parseInt(cn.group(1)),
                    Integer.parseInt(cn.group(2))), LocalDate.of(y(anchor, zone),
                    Integer.parseInt(cn.group(3)), Integer.parseInt(cn.group(4))), zone);
        }
        Matcher iso = ISO_RANGE.matcher(s);
        if (iso.find()) {
            return range(iso.group(), LocalDate.of(Integer.parseInt(iso.group(1)),
                    Integer.parseInt(iso.group(2)), Integer.parseInt(iso.group(3))),
                    LocalDate.of(Integer.parseInt(iso.group(4)),
                            Integer.parseInt(iso.group(5)), Integer.parseInt(iso.group(6))), zone);
        }
        // 走到这里说明没有"两个完整日期"。但如果句子里有连接词、又只解析出一个日期，
        // 那是残缺区间（「11月20日到」）：必须澄清，不能退化成单日。
        if (RANGE_HINT.matcher(s).find() && dateCount(s) == 1) {
            return TimeParseResult.clarify(s.trim(), "RANGE_INCOMPLETE",
                    "区间只识别出一端。请写完整，例如「11月20日到11月25日」或「最近7天」。");
        }
        return null;
    }

    /** 构造闭区间结果；两端倒置时自动交换，不报错（用户常见手误，交换语义无歧义）。 */
    private static TimeParseResult range(String matched, LocalDate a, LocalDate b, ZoneId zone) {
        LocalDate from = a.isAfter(b) ? b : a;
        LocalDate to = a.isAfter(b) ? a : b;
        return TimeParseResult.resolved(startOfDay(from, zone), endOfDay(to, zone), matched, "ABS_RANGE");
    }

    /** 句子里出现了几个日期写法（ISO 与中文各算一次，允许重叠句里混写）。 */
    private static int dateCount(String s) {
        int n = 0;
        Matcher iso = ABS_DATE.matcher(s);
        while (iso.find()) {
            n++;
        }
        Matcher cny = CN_DATE_YEAR.matcher(s);
        while (cny.find()) {
            n++;
        }
        // 带年份写法已经吃掉「N月N日」，同位置不再被 CN_DATE 计数，避免重复计。
        String rest = CN_DATE_YEAR.matcher(s).replaceAll(" ");
        Matcher cn = CN_DATE.matcher(rest);
        while (cn.find()) {
            n++;
        }
        return n;
    }

    private static int y(Instant anchor, ZoneId zone) {
        return LocalDate.ofInstant(anchor, zone).getYear();
    }

    private TimeParseResult parseAbsolute(String s, Instant anchor, ZoneId zone) {
        LocalDate day = null;
        Matcher m = ABS_DATE.matcher(s);
        if (m.find()) {
            day = LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)));
        } else {
            // 带年份的中文日期先匹配：CN_DATE 会把「2025年10月1日」当成当年的 10月1日。
            Matcher cy = CN_DATE_YEAR.matcher(s);
            if (cy.find()) {
                day = LocalDate.of(Integer.parseInt(cy.group(1)), Integer.parseInt(cy.group(2)),
                        Integer.parseInt(cy.group(3)));
            } else {
                Matcher c = CN_DATE.matcher(s);
                if (c.find()) {
                    LocalDate today = LocalDate.ofInstant(anchor, zone);
                    day = LocalDate.of(today.getYear(), Integer.parseInt(c.group(1)), Integer.parseInt(c.group(2)));
                }
            }
        }
        if (day == null) {
            return null;
        }
        return withOptionalTime(s, day, zone, "ABS_DATE");
    }

    // ---------------------------------------------------------------- 相对日

    private TimeParseResult parseRelativeDay(String s, Instant anchor, ZoneId zone) {
        LocalDate today = LocalDate.ofInstant(anchor, zone);
        int offset;
        String word;
        if (s.contains("前天")) {
            offset = -2;
            word = "前天";
        } else if (s.contains("昨天") || s.contains("昨日")) {
            offset = -1;
            word = "昨天";
        } else if (s.contains("明天")) {
            offset = 1;
            word = "明天";
        } else if (s.contains("今天") || s.contains("今日")) {
            offset = 0;
            word = "今天";
        } else {
            return null;
        }
        return withOptionalTime(s, today.plusDays(offset), zone, "REL_DAY", word);
    }

    // ---------------------------------------------------------------- 仅有日期 + 可选时段/时刻

    private TimeParseResult withOptionalTime(String s, LocalDate day, ZoneId zone, String rule) {
        return withOptionalTime(s, day, zone, rule, null);
    }

    private TimeParseResult withOptionalTime(String s, LocalDate day, ZoneId zone, String rule, String hint) {
        String matched = hint == null ? s : hint;
        int[] period = periodRange(s);
        Matcher hm = HOUR.matcher(s);
        if (hm.find()) {
            int hour = chineseNumber(hm.group(1));
            if (hour >= 0 && hour <= 23) {
                if (period != null && hour < 12 && period[0] >= 12) {
                    // "下午三点" 的三点是 12 小时制写法，按上午下界折算
                    hour = hour + 12;
                }
                LocalDateTime t = day.atTime(LocalTime.of(hour, 0));
                return TimeParseResult.resolved(t.atZone(zone).toInstant(),
                        t.plusHours(1).minusNanos(1).atZone(zone).toInstant(), matched, rule);
            }
        }
        if (period != null) {
            LocalDateTime from = day.atTime(LocalTime.of(period[0], 0));
            LocalDateTime to = day.atTime(LocalTime.of(period[1], 59, 59, 999_999_999));
            return TimeParseResult.resolved(from.atZone(zone).toInstant(), to.atZone(zone).toInstant(), matched, rule);
        }
        return TimeParseResult.resolved(startOfDay(day, zone), endOfDay(day, zone), matched, rule);
    }

    private TimeParseResult parsePeriodOnly(String s, Instant anchor, ZoneId zone) {
        int[] period = periodRange(s);
        if (period == null) {
            return null;
        }
        LocalDate today = LocalDate.ofInstant(anchor, zone);
        if (today.getDayOfMonth() == 1) {
            // 月初第一天说"上旬"之类的相对词不在骨架范围，这里只处理当日时段
            return null;
        }
        return withOptionalTime(s, today, zone, "PERIOD");
    }

    /** 返回 {起始小时, 结束小时}；无时段词返回 null。 */
    private static int[] periodRange(String s) {
        for (String[] p : PERIODS) {
            if (s.contains(p[0])) {
                return new int[]{Integer.parseInt(p[1]), Integer.parseInt(p[2])};
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 辅助

    private static Instant startOfDay(LocalDate day, ZoneId zone) {
        return day.atStartOfDay(zone).toInstant();
    }

    private static Instant endOfDay(LocalDate day, ZoneId zone) {
        return day.atTime(LocalTime.of(23, 59, 59, 999_000_000)).atZone(zone).toInstant();
    }

    /**
     * 中文数字转整数，覆盖 0–99（"二十三""十一""三"）。
     *
     * <p>只做到 99：时间表达里超过 99 的数（"最近 365 天"）用户会写阿拉伯数字，
     * 为这种场景写一套完整中文数字解析没有收益。
     */
    static int chineseNumber(String raw) {
        if (raw == null || raw.isBlank()) {
            return -1;
        }
        String s = raw.trim();
        if (s.chars().allMatch(Character::isDigit)) {
            try {
                return Integer.parseInt(s);
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        String digits = "零一二三四五六七八九";
        int ten = s.indexOf('十');
        if (ten < 0) {
            int v = digits.indexOf(s.charAt(0));
            return s.length() == 1 ? v : -1;
        }
        int high = ten == 0 ? 1 : digits.indexOf(s.charAt(0));
        int low = ten == s.length() - 1 ? 0 : digits.indexOf(s.charAt(ten + 1));
        if (high < 0 || low < 0) {
            return -1;
        }
        return high * 10 + low;
    }
}

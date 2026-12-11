package com.campus.realtime.core.model;

/**
 * 排行榜条目的分值口径（Redis ZSET {@code rank:course} / {@code rank:club}）。
 *
 * <p>分值 = 滑动窗口内的行为加权计数，写入用 {@code ZADD}（覆盖）或 {@code ZINCRBY}（累加）。
 * 课程热度取「选课 + 浏览 + 收藏」加权；社团热度取「加入 + 活动报名」加权。
 * 权重集中在此类，便于讲解时解释分值的业务含义。</p>
 */
public final class RankScore {

    /** 课程：选课 3 分、浏览 1 分、收藏 2 分。 */
    public static final class Course {
        public static final int W_SELECT = 3;
        public static final int W_VIEW = 1;
        public static final int W_FAVORITE = 2;

        private Course() {
        }

        public static int weightOf(String action) {
            if (action == null) {
                return 0;
            }
            switch (action.trim().toUpperCase()) {
                case "SELECT":
                case "SELECT_COURSE":
                    return W_SELECT;
                case "VIEW":
                case "VIEW_COURSE":
                    return W_VIEW;
                case "FAVORITE":
                case "FAVORITE_COURSE":
                    return W_FAVORITE;
                default:
                    return 0;
            }
        }
    }

    /** 社团：加入 5 分、活动报名 3 分、浏览 1 分。 */
    public static final class Club {
        public static final int W_JOIN = 5;
        public static final int W_ACTIVITY = 3;
        public static final int W_VIEW = 1;

        private Club() {
        }

        public static int weightOf(String action) {
            if (action == null) {
                return 0;
            }
            switch (action.trim().toUpperCase()) {
                case "JOIN":
                case "JOIN_CLUB":
                    return W_JOIN;
                case "ACTIVITY":
                case "SIGNUP_ACTIVITY":
                    return W_ACTIVITY;
                case "VIEW":
                case "VIEW_CLUB":
                    return W_VIEW;
                default:
                    return 0;
            }
        }
    }

    /** 排行趋势（与 API 契约 §5.6 的 {@code trend} 字段一致）。 */
    public enum Trend {
        UP, DOWN, FLAT;

        public String json() {
            return name().toLowerCase();
        }
    }

    private RankScore() {
    }
}

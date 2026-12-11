package com.campus.graph.engine;

/**
 * 敏感字段脱敏。纯函数，无状态，不依赖场景配置。
 *
 * <p>为什么集中在一处：手机号、邮箱、姓名的脱敏规则一旦散落在各服务各自实现，
 * 迟早出现"这个接口脱了、那个接口没脱"的漏口。规则放这里，调用方只选动作。
 *
 * <p>输入为空时返回空而不是抛异常：缺字段本身不是错误，
 * 让响应因为一个空字段整体 500 才是真错误。
 * 输入格式不合法（如手机号不足 7 位）时按 {@link #GENERIC} 处理，
 * 宁可少暴露几位，不因为"格式不认识"就把原文透出去。
 */
public final class SensitiveMasker {

    /** 通用遮蔽：保留首尾各 1 位，中间定长星号。不按原长输出，避免长度本身成为信息。 */
    public static final String GENERIC = "generic";

    public static final String MASK = "mask";
    public static final String HASH = "hash";
    public static final String AGGREGATE = "aggregate";
    public static final String NONE = "none";

    private SensitiveMasker() {
    }

    /**
     * 按动作分发。未知动作回落到 mask 而不是 none：
     * 配置写错的后果应该是"多遮一点"，不该是"漏出原文"。
     */
    public static String apply(String value, String action) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        String act = action == null || action.isBlank() ? MASK : action;
        return switch (act) {
            case NONE -> value;
            case HASH -> hash(value);
            case AGGREGATE -> aggregate(value);
            case MASK, GENERIC -> mask(value);
            default -> mask(value);
        };
    }

    /** 手机号。11 位保留前 3 后 4；其它长度按通用规则，不硬凑成手机号样式。 */
    public static String maskPhone(String phone) {
        if (phone == null || phone.isEmpty()) {
            return phone;
        }
        if (phone.length() == 11) {
            return phone.substring(0, 3) + "****" + phone.substring(7);
        }
        return mask(phone);
    }

    /** 邮箱：只留首字符与域名。域名保留是因为"哪家邮箱"通常不构成身份识别。 */
    public static String maskEmail(String email) {
        if (email == null || email.isEmpty()) {
            return email;
        }
        int at = email.indexOf('@');
        if (at <= 0) {
            return mask(email);
        }
        return email.charAt(0) + "***" + email.substring(at);
    }

    /** 姓名：两字留姓，三字及以上留首尾，中间定长星号。 */
    public static String maskName(String name) {
        if (name == null || name.isEmpty()) {
            return name;
        }
        if (name.length() <= 1) {
            return "*";
        }
        if (name.length() == 2) {
            return name.charAt(0) + "*";
        }
        return name.charAt(0) + "*" + name.charAt(name.length() - 1);
    }

    /** 证件号：保留前 4 后 2。位数过短按通用规则，避免整串被拼出来。 */
    public static String maskIdCard(String id) {
        if (id == null || id.isEmpty()) {
            return id;
        }
        if (id.length() < 8) {
            return mask(id);
        }
        return id.substring(0, 4) + "**********" + id.substring(id.length() - 2);
    }

    /**
     * 经纬度：按小区块模糊，不按小数位截断。
     * 截断到 3 位小数约 100 米，仍能定位到楼；按 0.01 度取整才到街区级别。
     */
    public static double maskCoordinate(double value) {
        return Math.round(value * 100d) / 100d;
    }

    /** 通用掩码：保留首尾各 1 位，中间固定 4 个星号。长度不跟随原文。 */
    public static String mask(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        if (value.length() == 1) {
            return "*";
        }
        if (value.length() == 2) {
            return value.charAt(0) + "*";
        }
        return value.charAt(0) + "****" + value.charAt(value.length() - 1);
    }

    /**
     * 哈希：不可逆地替换原值，用于"要保留关联性但不需要看原文"的场景（如日志关联 id）。
     * 用 SHA-256 前 16 位十六进制，够区分、又不至于把整串哈希写进响应。
     */
    public static String hash(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", bytes[i]));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            // SHA-256 是 JRE 必备算法，走到这里说明运行环境异常；返回掩码而不是原文
            return mask(value);
        }
    }

    /**
     * 聚合：把精确值压到粗粒度区间，用于"要给值但不给精度"的统计字段。
     * 数字按量级取整（个位/十位/百位随数值增大），非数字退回通用掩码。
     */
    public static String aggregate(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        try {
            double d = Double.parseDouble(value);
            return String.valueOf(roundToMagnitude(d));
        } catch (NumberFormatException e) {
            return mask(value);
        }
    }

    /** 取整到有效量级：<10 取整，<100 到十位，<1000 到百位，更大的到千位。 */
    static double roundToMagnitude(double value) {
        double abs = Math.abs(value);
        long step;
        if (abs < 10d) {
            step = 1L;
        } else if (abs < 100d) {
            step = 10L;
        } else if (abs < 1000d) {
            step = 100L;
        } else {
            step = 1000L;
        }
        return Math.round(value / step) * step;
    }
}

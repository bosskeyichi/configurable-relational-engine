package com.campus.ai.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 内容审核日志（{@code campus_ai.moderate_log}，db §7.3）。
 *
 * <p><b>隐私要求</b>：只存文本 md5，<b>不存原文</b>（架构 §9.3「审核日志只存 md5 不存原文」）。</p>
 */
@Repository
public class ModerateLogRepository {

    private final JdbcTemplate jdbc;

    public ModerateLogRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void save(long userId, String scene, String text, String riskLevel, String hitWords,
                     String suggestion, String engine) {
        try {
            jdbc.update("INSERT INTO moderate_log (user_id, scene, text_md5, risk_level, hit_words, suggestion, engine, created_at) "
                            + "VALUES (?,?,?,?,?,?,?,CURRENT_TIMESTAMP)",
                    userId, scene == null ? "OTHER" : scene, md5(text), riskLevel,
                    hitWords == null || hitWords.isBlank() ? null : hitWords, suggestion, engine);
        } catch (Exception ignore) {
            // 日志写入失败不影响审核结果返回
        }
    }

    static String md5(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "00000000000000000000000000000000";
        }
    }
}

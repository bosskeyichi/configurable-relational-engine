package com.campus.graph.engine;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * 事件幂等键。
 *
 * <p>构成：{@code sceneId + eventType + 各幂等字段值}，用 0x1F 连接后取 SHA-256。
 * 用分隔符而不是直接拼接，是为了让 ("ab","c") 与 ("a","bc") 算出不同键。
 *
 * <p>为什么是 SHA-256 而不是原样拼接：幂等字段可能含敏感值（手机号、身份证），
 * 落进 event_log 后原样存储等于把明文又抄了一份。哈希后只保留"能判重"这一个用途。
 */
public final class SceneEventKey {

    /** 字段分隔符：控制在 ASCII 与常见业务字符之外，避免字段值里出现 */
    private static final char SEP = '\u001f';

    private SceneEventKey() {
    }

    public static String compute(String sceneId, SceneModel.EventTypeDef eventType, JsonNode payload) {
        List<String> parts = new ArrayList<>();
        parts.add(sceneId);
        parts.add(eventType.key());
        for (String path : eventType.idempotencyKey()) {
            parts.add(EffectPathResolver.resolveText(path, payload, eventType.key(), -1));
        }
        return sha256(String.join(String.valueOf(SEP), parts));
    }

    static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new SceneConfigException("SHA-256 不可用：" + e.getMessage());
        }
    }
}

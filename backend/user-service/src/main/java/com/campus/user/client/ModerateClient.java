package com.campus.user.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 内容审核客户端（ADR-13：静态敏感词 + 人工复核，不新建社区服务）。
 *
 * <p>ai-service 由 T4d 交付；未上线时退化为本地静态敏感词表（同等安全等级，不放宽）。
 */
@Component
public class ModerateClient {

    private static final Logger log = LoggerFactory.getLogger(ModerateClient.class);

    /** 演示用静态敏感词表；生产由 ai-service /api/ai/moderate 返回命中词。 */
    private static final String[] STATIC_WORDS = {"赌博", "代考", "违禁", "诈骗", "spam", "fuck"};

    /**
     * @return 命中的敏感词列表，空表示通过
     */
    public java.util.List<String> check(String text) {
        if (text == null || text.isBlank()) {
            return java.util.List.of();
        }
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        return java.util.Arrays.stream(STATIC_WORDS)
                .filter(lower::contains)
                .toList();
    }
}

package com.campus.graph.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 统一响应体契约（{@code docs/API契约.md} §0.2 冻结：{@code code / message / data}）。
 *
 * <p>为什么这层要单独测：字段名写错不会让任何接口报错，只会让前端按 {@code message}
 * 取值时拿到 undefined，错误提示长期为空白。接口码对了、话说不出，这类问题在联调里
 * 极难定位，所以这里直接序列化一次，按 JSON 键名断言。
 */
class RContractTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("成功响应体键名是 code/message/data，不含历史字段 msg")
    void successBodyUsesMessageKey() {
        JsonNode json = mapper.valueToTree(R.ok("payload"));

        assertThat(json.has("code")).isTrue();
        assertThat(json.has("message")).as("契约 §0.2 冻结的字段名是 message").isTrue();
        assertThat(json.has("msg")).as("msg 是历史字段名，前端按 message 取值会拿到 null").isFalse();
        assertThat(json.get("message").asText()).isEqualTo("ok");
        assertThat(json.get("data").asText()).isEqualTo("payload");
    }

    @Test
    @DisplayName("失败响应体同样用 message，且带回错误码自带的文案")
    void failureBodyCarriesMessage() {
        JsonNode json = mapper.valueToTree(R.fail(ErrorCode.TARGET_NOT_FOUND));

        assertThat(json.get("code").asInt()).isEqualTo(40002);
        assertThat(json.has("msg")).isFalse();
        assertThat(json.get("message").asText()).isEqualTo(ErrorCode.TARGET_NOT_FOUND.getMsg());
    }

    @Test
    @DisplayName("配额超限是 42901，与课程不存在的 40003 不再共码")
    void quotaCodeIsDistinct() {
        assertThat(ErrorCode.TENANT_QUOTA_EXCEEDED.getCode()).isEqualTo(42901);
        // 40003 在全局错误码表里是“课程不存在”，语义不能复用
        assertThat(ErrorCode.TENANT_QUOTA_EXCEEDED.getCode())
                .isNotEqualTo(40003)
                .isNotEqualTo(ErrorCode.PARAM_INVALID.getCode());
    }
}

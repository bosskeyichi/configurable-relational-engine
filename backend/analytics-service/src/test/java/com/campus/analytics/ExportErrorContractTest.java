package com.campus.analytics;

import com.campus.analytics.common.ApiResponse;
import com.campus.analytics.common.BizException;
import com.campus.analytics.common.ErrorCode;
import com.campus.analytics.common.GlobalExceptionHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 异常响应体的 message 透出规则（第十七轮 t73 缺陷2）。
 *
 * <h3>为什么要有这个测试</h3>
 * t71 实测三种不同失败（taskId 不存在 / 缺 X-Task-Id / reportType 非法）全部返回
 * {@code {code:10001, message:"参数校验失败"}}——前端只能按场景自己翻译文案，
 * 日志与排障也拿不到线索。
 *
 * <p>修法是让 {@code BizException} 的具体 message 透出，但**只对 BizException**：
 * {@code handleParam} 与兜底 {@code handleOther} 的 message 可能含内部路径或堆栈片段。
 * 这个边界是本测试的重点——只测「BizException 的 message 透出了」不够，
 * 还要测「其他路径没被顺手放开」。
 */
class ExportErrorContractTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    @DisplayName("BizException 的具体 message 透出给客户端")
    void bizMessageIsExposed() {
        ResponseEntity<ApiResponse<Void>> resp =
                handler.handleBiz(new BizException(ErrorCode.PARAM_INVALID, "缺少 X-Task-Id 头"));

        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getMessage()).isEqualTo("缺少 X-Task-Id 头");
        assertThat(resp.getBody().getCode()).isEqualTo(ErrorCode.PARAM_INVALID.getCode());
    }

    @Test
    @DisplayName("三种不同失败的 message 各不相同（t71 实测时三者完全一样）")
    void differentFailuresHaveDifferentMessages() {
        String m1 = handler.handleBiz(new BizException(ErrorCode.PARAM_INVALID, "缺少 X-Task-Id 头"))
                .getBody().getMessage();
        String m2 = handler.handleBiz(new BizException(ErrorCode.PARAM_INVALID, "导出文件不存在或已过期"))
                .getBody().getMessage();
        String m3 = handler.handleBiz(new BizException(ErrorCode.PARAM_INVALID, "reportType 非法"))
                .getBody().getMessage();

        assertThat(m1).isNotEqualTo(m2);
        assertThat(m2).isNotEqualTo(m3);
        assertThat(m1).isNotEqualTo(m3);
    }

    @Test
    @DisplayName("BizException 无具体 message 时保留错误码通用文案，不变成 null/空串")
    void bizWithoutMessageKeepsGenericText() {
        ResponseEntity<ApiResponse<Void>> resp =
                handler.handleBiz(new BizException(ErrorCode.PARAM_INVALID));

        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getMessage())
                .as("空 message 覆盖会把文案变成空白，比通用文案更难排查")
                .isEqualTo(ErrorCode.PARAM_INVALID.getMessage());
    }

    /**
     * 边界：参数异常与兜底异常**不**透出具体 message。
     *
     * <p>这是本次改动最容易越界的地方——「让 message 透出」听起来是全局改进，
     * 但那会把 {@code handleOther} 捕获的内部异常消息（可能含 SQL、路径、堆栈片段）
     * 送到客户端。本测试钉住这条边界。
     */
    @Test
    @DisplayName("参数异常不透出具体 message（防内部信息泄露）")
    void paramExceptionDoesNotLeakMessage() {
        ResponseEntity<ApiResponse<Void>> resp =
                handler.handleParam(new IllegalArgumentException("/opt/app/secret/path.xlsx 解析失败"));

        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getMessage())
                .isEqualTo(ErrorCode.PARAM_INVALID.getMessage());
        assertThat(resp.getBody().getMessage()).doesNotContain("/opt/app/secret");
    }

    @Test
    @DisplayName("兜底异常不透出具体 message，也不把堆栈带进响应")
    void unexpectedExceptionDoesNotLeakMessage() {
        ResponseEntity<ApiResponse<Void>> resp =
                handler.handleOther(new IllegalStateException("jdbc://internal-host:5432 连接失败"));

        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getMessage()).isEqualTo(ErrorCode.INTERNAL.getMessage());
        assertThat(resp.getBody().getMessage()).doesNotContain("internal-host");
    }

    // ---------------------------------------------------------------- @Valid 注解文案（t74）

    /**
     * 三种注解文案必须各自透出（第十七轮 t74）。
     *
     * <p>这些文案本来就写在 {@code ExportRequest} 的 {@code @NotBlank}/{@code @Pattern} 上，
     * 只是被 {@code handleParam} 丢了。本组用例钉住「取回来之后确实到得了调用方」。
     */
    @Test
    @DisplayName("reportType 不在白名单 → 透出注解文案，错误码仍是 10001")
    void patternMessageForReportType() {
        ResponseEntity<ApiResponse<Void>> resp = handler.handleParam(
                validationFailure("reportType", "reportType 不在白名单内"));

        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getMessage()).isEqualTo("reportType 不在白名单内");
        // 错误码不变：契约 §9.3 规定 10001，前端按它判定，改了会让前端分支失效
        assertThat(resp.getBody().getCode()).isEqualTo(ErrorCode.PARAM_INVALID.getCode());
    }

    @Test
    @DisplayName("format 非法 → 透出注解文案")
    void patternMessageForFormat() {
        ResponseEntity<ApiResponse<Void>> resp = handler.handleParam(
                validationFailure("format", "format 只支持 XLSX 或 PDF"));

        assertThat(resp.getBody().getMessage()).isEqualTo("format 只支持 XLSX 或 PDF");
    }

    @Test
    @DisplayName("reportType 为空 → 透出 NotBlank 文案，与 Pattern 文案不同")
    void notBlankMessageForReportType() {
        ResponseEntity<ApiResponse<Void>> resp = handler.handleParam(
                validationFailure("reportType", "reportType 不能为空"));

        assertThat(resp.getBody().getMessage()).isEqualTo("reportType 不能为空");
        assertThat(resp.getBody().getMessage()).isNotEqualTo("reportType 不在白名单内");
    }

    /**
     * 边界：校验异常但没有字段级文案时回落通用文案，不透 null。
     *
     * <p>注解未写 message 时 {@code getDefaultMessage()} 可能为 null；
     * 直接透出去会让前端拿到 {@code message: null}，比通用文案更难排查。
     */
    @Test
    @DisplayName("校验异常但无字段文案 → 回落通用文案，不透 null")
    void validationWithoutMessageFallsBackToGeneric() {
        ResponseEntity<ApiResponse<Void>> resp = handler.handleParam(
                validationFailure("reportType", null));

        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getMessage()).isEqualTo(ErrorCode.PARAM_INVALID.getMessage());
    }

    /** 构造一个带字段级 message 的 MethodArgumentNotValidException。 */
    private static org.springframework.web.bind.MethodArgumentNotValidException validationFailure(
            String field, String message) {
        org.springframework.validation.BeanPropertyBindingResult binding =
                new org.springframework.validation.BeanPropertyBindingResult(new Object(), "req");
        binding.addError(new org.springframework.validation.FieldError("req", field, message));
        return new org.springframework.web.bind.MethodArgumentNotValidException(
                new org.springframework.core.MethodParameter(
                        ExportErrorContractTest.class.getDeclaredMethods()[0], -1), binding);
    }
}

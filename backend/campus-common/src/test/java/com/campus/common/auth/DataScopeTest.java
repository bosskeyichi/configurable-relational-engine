package com.campus.common.auth;

import com.campus.common.api.ErrorCode;
import com.campus.common.exception.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 数据范围解析（ADR-06 / Q-C2）。四种 scope 的字符串形态必须与网关头严格一致。
 */
class DataScopeTest {

    @Test
    @DisplayName("ALL / SELF 解析")
    void parseSimple() {
        assertThat(DataScope.parse("ALL").getType()).isEqualTo(DataScope.Type.ALL);
        assertThat(DataScope.parse("SELF").getType()).isEqualTo(DataScope.Type.SELF);
    }

    @Test
    @DisplayName("COLLEGE:12 与 CLASS:301 带取值")
    void parseWithValue() {
        DataScope college = DataScope.parse("COLLEGE:12");
        assertThat(college.getType()).isEqualTo(DataScope.Type.COLLEGE);
        assertThat(college.getValue()).isEqualTo("12");
        assertThat(college.toScopeString()).isEqualTo("COLLEGE:12");

        DataScope clazz = DataScope.parse("CLASS:301");
        assertThat(clazz.getType()).isEqualTo(DataScope.Type.CLASS);
        assertThat(clazz.getValue()).isEqualTo("301");
    }

    @Test
    @DisplayName("大小写与空白容错")
    void parseLenient() {
        assertThat(DataScope.parse(" class:301 ").getType()).isEqualTo(DataScope.Type.CLASS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "COLLEGE:", "UNKNOWN", "CLASS"})
    @DisplayName("非法范围一律 403/30002")
    void parseInvalid(String raw) {
        assertThatThrownBy(() -> DataScope.parse(raw))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .isEqualTo(ErrorCode.DATA_SCOPE_FORBIDDEN));
    }

    @Test
    @DisplayName("缺失范围视为越权（不放行）")
    void nullIsRejected() {
        assertThatThrownBy(() -> DataScope.parse(null)).isInstanceOf(BizException.class);
    }
}

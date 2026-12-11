package com.campus.auth.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ADR-15 账号锁定：连续 5 次失败锁定 15 分钟。
 */
@ExtendWith(MockitoExtension.class)
class LoginAttemptGuardTest {

    @Mock private StringRedisTemplate redisTemplate;
    @Mock private ValueOperations<String, String> valueOps;

    private LoginAttemptGuard guard;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        guard = new LoginAttemptGuard(redisTemplate);
    }

    @Test
    @DisplayName("计数 0-4 未锁定，5 次即锁定")
    void lockAtFiveFailures() {
        when(valueOps.get("auth:fail:20210001")).thenReturn("4");
        assertThat(guard.isLocked("20210001")).isFalse();

        when(valueOps.get("auth:fail:20210001")).thenReturn("5");
        assertThat(guard.isLocked("20210001")).isTrue();
    }

    @Test
    @DisplayName("首次失败设置 15 分钟 TTL")
    void firstFailureSetsTtl() {
        when(valueOps.increment("auth:fail:20210001")).thenReturn(1L);
        when(redisTemplate.getExpire("auth:fail:20210001")).thenReturn(900L);

        long failures = guard.recordFailure("20210001");

        assertThat(failures).isEqualTo(1L);
        verify(redisTemplate).expire("auth:fail:20210001", Duration.ofMinutes(15));
    }

    @Test
    @DisplayName("登录成功清除失败计数")
    void clearOnSuccess() {
        guard.clear("20210001");
        verify(redisTemplate).delete("auth:fail:20210001");
    }

    @Test
    @DisplayName("Redis 无键时未锁定")
    void noKeyNotLocked() {
        when(valueOps.get(anyString())).thenReturn(null);
        assertThat(guard.isLocked("nobody")).isFalse();
    }

    @Test
    @DisplayName("剩余锁定时间来自 TTL")
    void remainingSeconds() {
        when(redisTemplate.getExpire(anyString())).thenReturn(300L);
        assertThat(guard.remainingLockSeconds("20210001")).isEqualTo(300L);
    }
}

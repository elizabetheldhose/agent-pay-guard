package io.github.elizabetheldhose.forensic.demo;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DemoRateLimiterUnitTest {

    @Test
    void failsClosedWhenRedisIsDown() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.increment(org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new RedisConnectionFailureException("down"));
        DemoRateLimiter limiter = new DemoRateLimiter(redis, new DemoProperties(true, 3, 5, 300,
                java.time.Duration.ofHours(24), java.time.Duration.ofMinutes(10), false, 20,
                java.time.Duration.ofSeconds(10), "", ""));

        assertThatThrownBy(() -> limiter.check("203.0.113.1")).isInstanceOf(TrustProblem.class)
                .satisfies(e -> assertThat(((TrustProblem) e).getStatus().value()).isEqualTo(503));
    }

    @Test
    void theIpIsStoredOnlyAsAHash() {
        assertThat(DemoRateLimiter.hash("203.0.113.1")).hasSize(32).doesNotContain("203").isEqualTo(
                DemoRateLimiter.hash("203.0.113.1"));
        assertThat(DemoRateLimiter.hash("203.0.113.2")).isNotEqualTo(DemoRateLimiter.hash("203.0.113.1"));
    }
}

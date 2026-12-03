package io.github.elizabetheldhose.forensic.demo;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;

/**
 * Per-IP limit on "Try the demo" accounts: {@code per-ip-hourly} per hour and {@code per-ip-daily} per 24 hours,
 * counted in Redis (atomic INCR). A refused try still counts, so hammering never gets cheaper. The IP is stored only
 * as a truncated SHA-256. If Redis cannot be reached no account is created (fail closed, 503).
 */
@Slf4j
@Component
@Profile("demo")
public class DemoRateLimiter {
    private final StringRedisTemplate redis;
    private final DemoProperties properties;

    public DemoRateLimiter(StringRedisTemplate redis, DemoProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    /** @throws DemoProblems.RateLimited when this IP is over either limit */
    public void check(String clientIp) {
        String id = hash(clientIp);
        try {
            Window hourly = count("demo:ip:h:" + id, Duration.ofHours(1));
            Window daily = count("demo:ip:d:" + id, Duration.ofHours(24));
            if (hourly.count() > properties.perIpHourly()) {
                throw new DemoProblems.RateLimited(
                        "Too many demo accounts from your network this hour. Please try again later.", hourly.retryAfter());
            }
            if (daily.count() > properties.perIpDaily()) {
                throw new DemoProblems.RateLimited(
                        "Too many demo accounts from your network today. Please try again tomorrow.", daily.retryAfter());
            }
        } catch (DataAccessException redisDown) {
            log.error("Demo rate limiter unavailable; refusing to create a demo account: {}",
                    redisDown.getClass().getSimpleName());
            throw DemoProblems.unavailable("demo_unavailable", "The demo is busy. Please try again in a minute.");
        }
    }

    private record Window(long count, long retryAfter) {}

    private Window count(String key, Duration ttl) {
        Long count = redis.opsForValue().increment(key);
        Long remaining = redis.getExpire(key, TimeUnit.SECONDS);
        if (count == null || count == 1 || remaining == null || remaining < 0) {
            redis.expire(key, ttl);
            remaining = ttl.toSeconds();
        }
        return new Window(count == null ? Long.MAX_VALUE : count, Math.max(1, remaining));
    }

    static String hash(String ip) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(ip.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

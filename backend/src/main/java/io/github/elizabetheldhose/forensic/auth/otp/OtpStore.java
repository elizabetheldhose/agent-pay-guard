package io.github.elizabetheldhose.forensic.auth.otp;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * OTP state in Redis. Every check-and-update is one Lua script, so concurrent requests cannot
 * slip past a limit or reuse a code. Key names carry only HMACs (see {@link OtpCrypto}); the
 * plain code is never sent to Redis.
 *
 * <pre>
 * otp:code:{phoneKey}      hash {mac, attempts}   TTL code-ttl
 * otp:lock:{phoneKey}      "1"                    TTL lock-duration
 * otp:cooldown:{phoneKey}  "1"                    TTL resend-cooldown
 * otp:sends:{phoneKey}     counter                TTL send-window (fixed window)
 * otp:ip:{ipKey}           counter                TTL send-window (fixed window)
 * </pre>
 */
@Component
@org.springframework.context.annotation.Profile("!demo")
public class OtpStore {

    /** Outcome of {@link #recordRequest}; {@code retryAfterMillis} is the wait the client should observe. */
    public enum RequestStatus { SENT, LOCKED, IP_LIMIT, COOLDOWN, PHONE_LIMIT }

    public record RequestResult(RequestStatus status, long retryAfterMillis) {}

    public enum CheckStatus { CHECK, LOCKED, MISSING }

    /** {@code attempts} counts this attempt; {@code mac} is set only for {@link CheckStatus#CHECK}. */
    public record CheckResult(CheckStatus status, long attempts, long retryAfterMillis, String mac) {}

    // The IP counter is bumped first so refused requests count too. Then: lock, IP limit,
    // cooldown, phone limit. Only a successful send counts toward the phone limit.
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> REQUEST = RedisScript.of("""
            local ip = redis.call('INCR', KEYS[4])
            if ip == 1 then redis.call('PEXPIRE', KEYS[4], ARGV[4]) end
            local lockTtl = redis.call('PTTL', KEYS[1])
            if lockTtl > 0 then return {'LOCKED', tostring(lockTtl)} end
            if ip > tonumber(ARGV[6]) then return {'IP_LIMIT', tostring(redis.call('PTTL', KEYS[4]))} end
            local cool = redis.call('PTTL', KEYS[2])
            if cool > 0 then return {'COOLDOWN', tostring(cool)} end
            local sends = tonumber(redis.call('GET', KEYS[3]) or '0')
            if sends >= tonumber(ARGV[5]) then return {'PHONE_LIMIT', tostring(redis.call('PTTL', KEYS[3]))} end
            if redis.call('INCR', KEYS[3]) == 1 then redis.call('PEXPIRE', KEYS[3], ARGV[4]) end
            redis.call('SET', KEYS[2], '1', 'PX', ARGV[3])
            redis.call('DEL', KEYS[5])
            redis.call('HSET', KEYS[5], 'mac', ARGV[1], 'attempts', '0')
            redis.call('PEXPIRE', KEYS[5], ARGV[2])
            return {'SENT', ARGV[3]}
            """, List.class);

    // Counts the attempt before the caller compares, so parallel guesses cannot exceed the limit:
    // an attempt beyond the limit locks without ever seeing the MAC.
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> CHECK = RedisScript.of("""
            local lockTtl = redis.call('PTTL', KEYS[2])
            if lockTtl > 0 then return {'LOCKED', '0', tostring(lockTtl)} end
            if redis.call('EXISTS', KEYS[1]) == 0 then return {'MISSING', '0', '0'} end
            local attempts = redis.call('HINCRBY', KEYS[1], 'attempts', 1)
            if attempts > tonumber(ARGV[1]) then
              redis.call('DEL', KEYS[1])
              redis.call('SET', KEYS[2], '1', 'PX', ARGV[2])
              return {'LOCKED', tostring(attempts), ARGV[2]}
            end
            return {'CHECK', tostring(attempts), '0', redis.call('HGET', KEYS[1], 'mac')}
            """, List.class);

    // Single use: only one of several concurrent correct verifies deletes the code and wins.
    private static final RedisScript<Long> CONSUME = RedisScript.of("""
            if redis.call('HGET', KEYS[1], 'mac') == ARGV[1] then
              redis.call('DEL', KEYS[1])
              return 1
            end
            return 0
            """, Long.class);

    private static final RedisScript<Long> LOCK = RedisScript.of("""
            redis.call('DEL', KEYS[1])
            redis.call('SET', KEYS[2], '1', 'PX', ARGV[1])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;

    public OtpStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public RequestResult recordRequest(String phoneKey, String ipKey, String mac, Duration codeTtl,
                                       Duration cooldown, Duration window, int maxPerPhone, int maxPerIp) {
        List<?> result = redis.execute(REQUEST,
                List.of(lockKey(phoneKey), "otp:cooldown:" + phoneKey, "otp:sends:" + phoneKey,
                        "otp:ip:" + ipKey, codeKey(phoneKey)),
                mac, ms(codeTtl), ms(cooldown), ms(window), String.valueOf(maxPerPhone), String.valueOf(maxPerIp));
        return new RequestResult(RequestStatus.valueOf(str(result, 0)), Long.parseLong(str(result, 1)));
    }

    public CheckResult check(String phoneKey, int maxAttempts, Duration lockDuration) {
        List<?> result = redis.execute(CHECK, List.of(codeKey(phoneKey), lockKey(phoneKey)),
                String.valueOf(maxAttempts), ms(lockDuration));
        CheckStatus status = CheckStatus.valueOf(str(result, 0));
        return new CheckResult(status, Long.parseLong(str(result, 1)), Long.parseLong(str(result, 2)),
                status == CheckStatus.CHECK ? str(result, 3) : null);
    }

    /** @return true if this call consumed the code */
    public boolean consume(String phoneKey, String mac) {
        Long consumed = redis.execute(CONSUME, List.of(codeKey(phoneKey)), mac);
        return consumed != null && consumed == 1L;
    }

    public void lock(String phoneKey, Duration lockDuration) {
        redis.execute(LOCK, List.of(codeKey(phoneKey), lockKey(phoneKey)), ms(lockDuration));
    }

    /** Removes a code that could not be delivered. */
    public void discardCode(String phoneKey) {
        redis.delete(codeKey(phoneKey));
    }

    static String codeKey(String phoneKey) {
        return "otp:code:" + phoneKey;
    }

    static String lockKey(String phoneKey) {
        return "otp:lock:" + phoneKey;
    }

    private static String ms(Duration duration) {
        return String.valueOf(duration.toMillis());
    }

    private static String str(List<?> result, int index) {
        if (result == null || result.size() <= index || result.get(index) == null) {
            throw new IllegalStateException("Unexpected OTP script result");
        }
        Object value = result.get(index);
        return value instanceof byte[] bytes ? new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
                : value.toString();
    }
}

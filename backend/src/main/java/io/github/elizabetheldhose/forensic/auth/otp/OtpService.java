package io.github.elizabetheldhose.forensic.auth.otp;

import io.github.elizabetheldhose.forensic.auth.config.AuthProperties;
import io.github.elizabetheldhose.forensic.auth.otp.OtpStore.CheckResult;
import io.github.elizabetheldhose.forensic.auth.otp.OtpStore.RequestResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * Issues and checks sign-in codes. Phones are masked in every log line and codes are never logged.
 *
 * <p>The request path does not look at accounts at all, so its response cannot reveal whether a
 * phone is registered. Redis errors fail closed (503).</p>
 */
@Slf4j
@Service
public class OtpService {
    private final OtpStore store;
    private final OtpCrypto crypto;
    private final OtpSender sender;
    private final AuthProperties properties;

    /** {@code sender} is required: with no {@link OtpSender} bean the context fails to start. */
    public OtpService(OtpStore store, OtpCrypto crypto, OtpSender sender, AuthProperties properties) {
        this.store = store;
        this.crypto = crypto;
        this.sender = sender;
        this.properties = properties;
    }

    /**
     * Sends a new code (replacing any previous one).
     *
     * @param clientIp the TCP peer address; forwarded headers are deliberately not trusted
     * @return seconds until another code may be requested
     */
    public long request(String phone, String clientIp) {
        requireValid(phone);
        String phoneKey = crypto.phoneKey(phone);
        String code = crypto.newCode();
        RequestResult result;
        try {
            result = store.recordRequest(phoneKey, crypto.ipKey(clientIp), crypto.codeMac(phone, code),
                    properties.codeTtl(), properties.resendCooldown(), properties.sendWindow(),
                    properties.maxSendsPerPhone(), properties.maxSendsPerIp());
        } catch (DataAccessException redisDown) {
            log.error("OTP store unavailable; refusing sign-in request");
            throw new OtpUnavailableException(redisDown);
        }

        long retryAfter = seconds(result.retryAfterMillis());
        switch (result.status()) {
            case SENT -> {
                deliver(phone, phoneKey, code);
                log.info("Sign-in code sent to {}", PhoneNumbers.mask(phone));
                return retryAfter;
            }
            case LOCKED -> {
                log.info("Sign-in code refused for {}: locked", PhoneNumbers.mask(phone));
                throw locked(retryAfter);
            }
            case COOLDOWN -> throw new OtpRateLimitedException(OtpRateLimitedException.COOLDOWN, retryAfter,
                    "Please wait before requesting another code.");
            case PHONE_LIMIT, IP_LIMIT -> {
                log.info("Sign-in code refused for {}: {}", PhoneNumbers.mask(phone), result.status());
                throw new OtpRateLimitedException(OtpRateLimitedException.RATE_LIMITED, retryAfter,
                        "Too many codes requested. Please try again later.");
            }
            default -> throw new IllegalStateException("Unhandled status " + result.status());
        }
    }

    /**
     * Checks a code. On success the code is consumed (single use).
     *
     * @throws InvalidOtpException     wrong, expired or already used
     * @throws OtpRateLimitedException the phone is locked (including by this attempt)
     */
    public void verify(String phone, String code) {
        requireValid(phone);
        String phoneKey = crypto.phoneKey(phone);
        try {
            CheckResult check = store.check(phoneKey, properties.maxAttempts(), properties.lockDuration());
            switch (check.status()) {
                case LOCKED -> throw locked(seconds(check.retryAfterMillis()));
                case MISSING -> throw new InvalidOtpException(null);
                case CHECK -> {
                    // Constant-time comparison of the keyed hashes.
                    if (code != null && OtpCrypto.macEquals(check.mac(), crypto.codeMac(phone, code))) {
                        if (store.consume(phoneKey, check.mac())) {
                            log.info("Sign-in code verified for {}", PhoneNumbers.mask(phone));
                            return;
                        }
                        // A concurrent request consumed it first.
                        throw new InvalidOtpException(null);
                    }
                    int remaining = (int) Math.max(0, properties.maxAttempts() - check.attempts());
                    if (remaining == 0) {
                        store.lock(phoneKey, properties.lockDuration());
                        log.warn("Too many wrong codes for {}; locked for {}", PhoneNumbers.mask(phone),
                                properties.lockDuration());
                        throw locked(properties.lockDuration().toSeconds());
                    }
                    log.info("Wrong sign-in code for {} ({} left)", PhoneNumbers.mask(phone), remaining);
                    throw new InvalidOtpException(remaining);
                }
                default -> throw new IllegalStateException("Unhandled status " + check.status());
            }
        } catch (DataAccessException redisDown) {
            log.error("OTP store unavailable; refusing verification");
            throw new OtpUnavailableException(redisDown);
        }
    }

    private void deliver(String phone, String phoneKey, String code) {
        try {
            sender.send(phone, code);
        } catch (RuntimeException failure) {
            // The send still counts toward the limits, so a failing provider cannot be used to spin.
            store.discardCode(phoneKey);
            log.error("Sign-in code delivery failed for {}", PhoneNumbers.mask(phone));
            throw new OtpUnavailableException(failure);
        }
    }

    private static OtpRateLimitedException locked(long retryAfterSeconds) {
        return new OtpRateLimitedException(OtpRateLimitedException.LOCKED, retryAfterSeconds,
                "Too many wrong codes. Sign-in for this number is paused; try again later.");
    }

    private static void requireValid(String phone) {
        if (!PhoneNumbers.isValid(phone)) {
            throw new InvalidPhoneException();
        }
    }

    private static long seconds(long millis) {
        return Math.max(1, (millis + 999) / 1000);
    }
}

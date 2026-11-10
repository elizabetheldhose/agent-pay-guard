package io.github.elizabetheldhose.forensic.cart.session;

import io.github.elizabetheldhose.forensic.cart.config.SessionProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * Shopper sessions, guest or signed in.
 *
 * <p>A signed-in session is the same kind of row with {@code user_id} set; each device has its
 * own row. The browser holds a random 256-bit token (base64url, 43 characters) in an HttpOnly cookie.
 * The database stores only {@code SHA-256(token bytes)}, so a database leak does not expose
 * usable session cookies.</p>
 */
@Service
public class ShopperSessionService {
    static final int TOKEN_BYTES = 32;

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final ShopperSessionRepository repository;
    private final SessionProperties properties;
    private final SecureRandom random;
    private final Clock clock;

    public ShopperSessionService(ShopperSessionRepository repository, SessionProperties properties,
                                 SecureRandom sessionTokenRandom, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.random = sessionTokenRandom;
        this.clock = clock;
    }

    /**
     * What the request's cookie says about the shopper's session.
     *
     * @param sessionId   the live session, if any
     * @param userId      the signed-in user; empty for guests
     * @param staleCookie the request carried a cookie that matches no live session
     */
    public record Lookup(Optional<Long> sessionId, Optional<Long> userId, boolean staleCookie) {
        public static Lookup none() {
            return new Lookup(Optional.empty(), Optional.empty(), false);
        }

        public boolean signedIn() {
            return userId.isPresent();
        }
    }

    /** A session created during this request; {@code token} must be sent to the browser. */
    public record NewSession(long id, String token) {}

    /**
     * Resolves the session from the request cookie. Never creates a session. A cookie that is
     * malformed, unknown or expired is reported as stale so the caller can clear it.
     */
    public Lookup lookup(HttpServletRequest request) {
        Optional<String> token = cookieValue(request);
        if (token.isEmpty()) {
            return Lookup.none();
        }
        Optional<byte[]> raw = decode(token.get());
        if (raw.isEmpty()) {
            return new Lookup(Optional.empty(), Optional.empty(), true);
        }
        return repository.findActive(sha256(raw.get()), clock.instant())
                .map(row -> new Lookup(Optional.of(row.id()), Optional.ofNullable(row.userId()), false))
                .orElseGet(() -> new Lookup(Optional.empty(), Optional.empty(), true));
    }

    /** Creates a guest session row. Call inside the write transaction so a failed write leaves no session. */
    public NewSession create() {
        return insert(null);
    }

    /** Creates a signed-in session with a fresh token. Call inside the sign-in transaction. */
    public NewSession createForUser(long userId) {
        return insert(userId);
    }

    /** Locks the session row until commit; false if it no longer exists. */
    public boolean lock(long sessionId) {
        return repository.lock(sessionId);
    }

    /** Deletes the session; its token stops working immediately. A guest cart goes with it. */
    public void delete(long sessionId) {
        repository.delete(sessionId);
    }

    private NewSession insert(Long userId) {
        byte[] raw = new byte[TOKEN_BYTES];
        random.nextBytes(raw);
        Instant now = clock.instant();
        long id = repository.insert(sha256(raw), userId, now, now.plus(properties.ttl()));
        return new NewSession(id, ENCODER.encodeToString(raw));
    }

    public void touch(long sessionId) {
        repository.touch(sessionId, clock.instant());
    }

    public ResponseCookie sessionCookie(String token) {
        return baseCookie(token).maxAge(properties.ttl()).build();
    }

    public ResponseCookie clearingCookie() {
        return baseCookie("").maxAge(Duration.ZERO).build();
    }

    private ResponseCookie.ResponseCookieBuilder baseCookie(String value) {
        return ResponseCookie.from(properties.cookieName(), value)
                .httpOnly(true)
                .secure(properties.cookieSecure())
                .sameSite("Lax")
                .path("/");
    }

    private Optional<String> cookieValue(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        for (Cookie cookie : cookies) {
            if (properties.cookieName().equals(cookie.getName()) && cookie.getValue() != null
                    && !cookie.getValue().isEmpty()) {
                return Optional.of(cookie.getValue());
            }
        }
        return Optional.empty();
    }

    private static Optional<byte[]> decode(String token) {
        if (token.length() != 43) {
            return Optional.empty();
        }
        try {
            byte[] raw = DECODER.decode(token);
            return raw.length == TOKEN_BYTES ? Optional.of(raw) : Optional.empty();
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    static byte[] sha256(byte[] raw) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(raw);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}

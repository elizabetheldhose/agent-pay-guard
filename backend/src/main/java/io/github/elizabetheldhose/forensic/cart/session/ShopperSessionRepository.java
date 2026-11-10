package io.github.elizabetheldhose.forensic.cart.session;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

@Repository
public class ShopperSessionRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public ShopperSessionRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A live session; {@code userId} is null for a guest session. */
    public record SessionRow(long id, Long userId) {}

    /** Returns the session with this token hash, if it exists and has not expired. */
    public Optional<SessionRow> findActive(byte[] tokenHash, Instant now) {
        return jdbc.query("""
                        SELECT id, user_id FROM shopper_session
                        WHERE token_hash = :hash AND expires_at > :now
                        """,
                new MapSqlParameterSource("hash", tokenHash).addValue("now", utc(now)),
                (rs, rowNum) -> new SessionRow(rs.getLong("id"), (Long) rs.getObject("user_id", Long.class)))
                .stream().findFirst();
    }

    /**
     * Locks the session row until commit. Sign-in takes this lock first so it follows the global
     * order {@code shopper_session → cart → cart_item}.
     *
     * @return false if the session no longer exists
     */
    public boolean lock(long sessionId) {
        return !jdbc.queryForList("SELECT id FROM shopper_session WHERE id = :id FOR UPDATE",
                new MapSqlParameterSource("id", sessionId), Long.class).isEmpty();
    }

    public void delete(long sessionId) {
        jdbc.update("DELETE FROM shopper_session WHERE id = :id", new MapSqlParameterSource("id", sessionId));
    }

    /** @param userId the signed-in user, or null for a guest session */
    public long insert(byte[] tokenHash, Long userId, Instant now, Instant expiresAt) {
        Long id = jdbc.queryForObject("""
                        INSERT INTO shopper_session (token_hash, user_id, created_at, last_seen_at, expires_at)
                        VALUES (:hash, :userId, :now, :now, :expiresAt)
                        RETURNING id
                        """,
                new MapSqlParameterSource("hash", tokenHash)
                        .addValue("userId", userId)
                        .addValue("now", utc(now))
                        .addValue("expiresAt", utc(expiresAt)),
                Long.class);
        if (id == null) {
            throw new IllegalStateException("Session insert returned no id.");
        }
        return id;
    }

    public void touch(long sessionId, Instant now) {
        jdbc.update("UPDATE shopper_session SET last_seen_at = :now WHERE id = :id",
                new MapSqlParameterSource("id", sessionId).addValue("now", utc(now)));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}

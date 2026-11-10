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

    /** Returns the id of the session with this token hash, if it exists and has not expired. */
    public Optional<Long> findActiveId(byte[] tokenHash, Instant now) {
        return jdbc.queryForList("""
                        SELECT id FROM shopper_session
                        WHERE token_hash = :hash AND expires_at > :now
                        """,
                new MapSqlParameterSource("hash", tokenHash).addValue("now", utc(now)),
                Long.class).stream().findFirst();
    }

    public long insert(byte[] tokenHash, Instant now, Instant expiresAt) {
        Long id = jdbc.queryForObject("""
                        INSERT INTO shopper_session (token_hash, created_at, last_seen_at, expires_at)
                        VALUES (:hash, :now, :now, :expiresAt)
                        RETURNING id
                        """,
                new MapSqlParameterSource("hash", tokenHash)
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

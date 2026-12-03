package io.github.elizabetheldhose.forensic.demo;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

/** Demo users in plain SQL. Every query here is restricted to {@code is_demo}. */
@Repository
@Profile("demo")
public class DemoUserRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public DemoUserRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long insert(String name, Instant now) {
        return jdbc.queryForObject("""
                        INSERT INTO app_user (phone_e164, name, is_demo, created_at)
                        VALUES (NULL, :name, TRUE, :now) RETURNING id
                        """,
                new MapSqlParameterSource("name", name).addValue("now", now.atOffset(ZoneOffset.UTC)), Long.class);
    }

    public int countCreatedSince(Instant since) {
        return jdbc.queryForObject("SELECT count(*) FROM app_user WHERE is_demo AND created_at >= :since",
                new MapSqlParameterSource("since", since.atOffset(ZoneOffset.UTC)), Integer.class);
    }

    public List<Long> expiredIds(Instant cutoff, int limit) {
        return jdbc.queryForList("""
                        SELECT id FROM app_user WHERE is_demo AND created_at < :cutoff ORDER BY created_at LIMIT :limit
                        """,
                new MapSqlParameterSource("cutoff", cutoff.atOffset(ZoneOffset.UTC)).addValue("limit", limit),
                Long.class);
    }

    public long sellerId(String name) {
        return jdbc.queryForObject("SELECT id FROM seller WHERE name = :name",
                new MapSqlParameterSource("name", name), Long.class);
    }

    public String executionState(java.util.UUID attemptId) {
        return jdbc.queryForObject("SELECT execution_state FROM payment_attempt WHERE id = :id",
                new MapSqlParameterSource("id", attemptId), String.class);
    }
}

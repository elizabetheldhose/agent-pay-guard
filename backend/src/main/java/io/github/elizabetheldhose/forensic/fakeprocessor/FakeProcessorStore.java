package io.github.elizabetheldhose.forensic.fakeprocessor;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The fake processor's own tables (schema {@code fake_processor}). Every statement commits alone. */
@Repository
@Profile({"dev", "test", "demo"})
class FakeProcessorStore {
    enum FaultMode {
        NONE, DECLINE, TIMEOUT_NO_CHARGE, CHARGE_THEN_TIMEOUT, ERROR_500_AFTER_CHARGE, ERROR_500_NO_CHARGE, SLOW
    }

    record Charge(UUID key, long amountPaise, String currency, String status, int requestCount, boolean inserted) {}

    record Fault(FaultMode mode, boolean sticky) {}

    private final NamedParameterJdbcTemplate jdbc;

    FakeProcessorStore(NamedParameterJdbcTemplate jdbc, FakeProcessorConfig.FakeProcessorSchema schema) {
        this.jdbc = jdbc;
    }

    /**
     * Stores the charge for {@code key} unless it already exists. A repeated key never charges again:
     * it bumps request_count and returns what was stored the first time (including a decline).
     */
    Charge charge(UUID key, long amountPaise, String currency, boolean decline) {
        return jdbc.queryForObject("""
                        INSERT INTO fake_processor.charge (key, amount_paise, currency, status)
                        VALUES (:key, :amount, :currency, :status)
                        ON CONFLICT (key) DO UPDATE SET request_count = fake_processor.charge.request_count + 1
                        RETURNING key, amount_paise, currency, status, request_count, (xmax = 0) AS inserted
                        """,
                new MapSqlParameterSource("key", key).addValue("amount", amountPaise).addValue("currency", currency)
                        .addValue("status", decline ? "DECLINED" : "SUCCEEDED"),
                (rs, n) -> new Charge(rs.getObject("key", UUID.class), rs.getLong("amount_paise"),
                        rs.getString("currency").trim(), rs.getString("status"), rs.getInt("request_count"),
                        rs.getBoolean("inserted")));
    }

    Optional<Charge> find(UUID key) {
        return list("WHERE key = :key", new MapSqlParameterSource("key", key)).stream().findFirst();
    }

    List<Charge> all() {
        return list("ORDER BY created_at, key", new MapSqlParameterSource());
    }

    private List<Charge> list(String tail, MapSqlParameterSource params) {
        return jdbc.query("SELECT key, amount_paise, currency, status, request_count "
                        + "FROM fake_processor.charge " + tail, params,
                (rs, n) -> new Charge(rs.getObject("key", UUID.class), rs.getLong("amount_paise"),
                        rs.getString("currency").trim(), rs.getString("status"), rs.getInt("request_count"), false));
    }

    /** The fault to apply to this request; a one-shot fault is used up atomically by the first caller. */
    FaultMode takeFault() {
        String mode = jdbc.queryForObject("""
                WITH cur AS (SELECT mode, sticky FROM fake_processor.fault WHERE id = 1 FOR UPDATE)
                UPDATE fake_processor.fault f
                SET mode = CASE WHEN cur.sticky THEN cur.mode ELSE 'NONE' END
                FROM cur WHERE f.id = 1
                RETURNING cur.mode
                """, new MapSqlParameterSource(), String.class);
        return FaultMode.valueOf(mode);
    }

    void setFault(FaultMode mode, boolean sticky) {
        jdbc.update("UPDATE fake_processor.fault SET mode = :mode, sticky = :sticky WHERE id = 1",
                new MapSqlParameterSource("mode", mode.name()).addValue("sticky", sticky && mode != FaultMode.NONE));
    }

    Fault fault() {
        return jdbc.queryForObject("SELECT mode, sticky FROM fake_processor.fault WHERE id = 1",
                new MapSqlParameterSource(),
                (rs, n) -> new Fault(FaultMode.valueOf(rs.getString("mode")), rs.getBoolean("sticky")));
    }
}

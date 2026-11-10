package io.github.elizabetheldhose.forensic.trust.ledger;

import io.github.elizabetheldhose.forensic.trust.crypto.CanonicalJson;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.crypto.UtcMicros;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/**
 * Tamper-evident ledger: one SHA-256 hash chain per user.
 *
 * <pre>
 * hash = SHA-256(UTF-8 of
 *   "limely-ledger-v1\n"
 *   "userId=" userId "\n"
 *   "seq=" seq "\n"
 *   "prevHash=" hex(prev_hash) "\n"
 *   "type=" type "\n"
 *   "createdAt=" yyyy-MM-ddTHH:mm:ss.SSSSSSZ (UTC, microseconds) "\n"
 *   "payload=" canonical JSON)
 * </pre>
 *
 * The first entry's prev_hash is 32 zero bytes. {@code ledger_head} holds the chain tip and is
 * locked FOR UPDATE by every append, so appends for one user are serialised. It is always the
 * LAST lock a trust transaction takes.
 */
@Service
public class LedgerService {
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public LedgerService(NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record Entry(long seq, String type, String payloadJson, String hashHex, Instant createdAt) {}

    public record Verification(boolean valid, long entries, Long firstBrokenSeq) {}

    /** Appends one entry inside the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public long append(long userId, String type, Map<String, ?> payload) {
        MapSqlParameterSource user = new MapSqlParameterSource("userId", userId);
        jdbc.update("""
                INSERT INTO ledger_head (user_id, last_seq, last_hash) VALUES (:userId, 0, :zero)
                ON CONFLICT (user_id) DO NOTHING
                """, new MapSqlParameterSource("userId", userId).addValue("zero", Hashing.ZERO_HASH));
        Map<String, Object> head = jdbc.queryForMap(
                "SELECT last_seq, last_hash FROM ledger_head WHERE user_id = :userId FOR UPDATE", user);
        long seq = ((Number) head.get("last_seq")).longValue() + 1;
        byte[] prevHash = (byte[]) head.get("last_hash");

        Instant createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        String payloadJson = CanonicalJson.write(payload);
        byte[] hash = hash(userId, seq, prevHash, type, createdAt, payloadJson);

        jdbc.update("""
                        INSERT INTO ledger_entry (user_id, seq, type, payload_json, prev_hash, hash, created_at)
                        VALUES (:userId, :seq, :type, :payload, :prev, :hash, :createdAt)
                        """,
                new MapSqlParameterSource("userId", userId).addValue("seq", seq).addValue("type", type)
                        .addValue("payload", payloadJson).addValue("prev", prevHash).addValue("hash", hash)
                        .addValue("createdAt", createdAt.atOffset(ZoneOffset.UTC)));
        jdbc.update("UPDATE ledger_head SET last_seq = :seq, last_hash = :hash WHERE user_id = :userId",
                new MapSqlParameterSource("userId", userId).addValue("seq", seq).addValue("hash", hash));
        return seq;
    }

    /**
     * Recomputes the user's whole chain from the stored rows. The first entry whose sequence,
     * prev_hash or hash does not match is reported. A chain whose tip does not match
     * {@code ledger_head} (entries removed from the end) is broken at {@code last entry + 1}.
     */
    @Transactional(readOnly = true)
    public Verification verify(long userId) {
        MapSqlParameterSource user = new MapSqlParameterSource("userId", userId);
        List<StoredEntry> rows = jdbc.query("""
                        SELECT seq, type, payload_json, prev_hash, hash, created_at
                        FROM ledger_entry WHERE user_id = :userId ORDER BY seq
                        """, user,
                (rs, n) -> new StoredEntry(rs.getLong("seq"), rs.getString("type"), rs.getString("payload_json"),
                        rs.getBytes("prev_hash"), rs.getBytes("hash"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()));
        List<Map<String, Object>> heads = jdbc.queryForList(
                "SELECT last_seq, last_hash FROM ledger_head WHERE user_id = :userId", user);

        byte[] expectedPrev = Hashing.ZERO_HASH;
        long expectedSeq = 1;
        for (StoredEntry row : rows) {
            boolean ok = row.seq() == expectedSeq
                    && Hashing.same(row.prevHash(), expectedPrev)
                    && Hashing.same(row.hash(),
                    hash(userId, row.seq(), row.prevHash(), row.type(), row.createdAt(), row.payloadJson()));
            if (!ok) {
                return new Verification(false, rows.size(), expectedSeq);
            }
            expectedPrev = row.hash();
            expectedSeq++;
        }
        long lastSeq = heads.isEmpty() ? 0 : ((Number) heads.getFirst().get("last_seq")).longValue();
        byte[] lastHash = heads.isEmpty() ? Hashing.ZERO_HASH : (byte[]) heads.getFirst().get("last_hash");
        if (lastSeq != rows.size() || !Hashing.same(lastHash, expectedPrev)) {
            return new Verification(false, rows.size(), expectedSeq);
        }
        return new Verification(true, rows.size(), null);
    }

    @Transactional(readOnly = true)
    public List<Entry> recent(long userId, int limit) {
        return jdbc.query("""
                        SELECT seq, type, payload_json, hash, created_at FROM ledger_entry
                        WHERE user_id = :userId ORDER BY seq DESC LIMIT :limit
                        """,
                new MapSqlParameterSource("userId", userId).addValue("limit", limit),
                (rs, n) -> new Entry(rs.getLong("seq"), rs.getString("type"), rs.getString("payload_json"),
                        Hashing.hex(rs.getBytes("hash")), rs.getObject("created_at", OffsetDateTime.class).toInstant()));
    }

    static byte[] hash(long userId, long seq, byte[] prevHash, String type, Instant createdAt, String payloadJson) {
        return Hashing.sha256("limely-ledger-v1\n"
                + "userId=" + userId + "\n"
                + "seq=" + seq + "\n"
                + "prevHash=" + Hashing.hex(prevHash) + "\n"
                + "type=" + type + "\n"
                + "createdAt=" + UtcMicros.format(createdAt) + "\n"
                + "payload=" + payloadJson);
    }

    private record StoredEntry(long seq, String type, String payloadJson, byte[] prevHash, byte[] hash,
                               Instant createdAt) {}
}

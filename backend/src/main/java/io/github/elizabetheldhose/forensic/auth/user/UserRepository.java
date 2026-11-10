package io.github.elizabetheldhose.forensic.auth.user;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/** Users and their addresses, in plain SQL like the cart. */
@Repository
public class UserRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public UserRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record UserRow(long id, String phoneE164, String name, String email) {}

    public record AddressRow(long id, String label, String line1, String city, String pincode) {}

    private static final RowMapper<UserRow> USER = (rs, rowNum) -> new UserRow(rs.getLong("id"),
            rs.getString("phone_e164"), rs.getString("name"), rs.getString("email"));

    private static final RowMapper<AddressRow> ADDRESS = (rs, rowNum) -> new AddressRow(rs.getLong("id"),
            rs.getString("label"), rs.getString("line1"), rs.getString("city"), rs.getString("pincode"));

    /** @return the new user's id, or empty if the phone already has an account */
    public Optional<Long> insertIfAbsent(String phone, Instant now) {
        return jdbc.queryForList("""
                        INSERT INTO app_user (phone_e164, created_at) VALUES (:phone, :now)
                        ON CONFLICT (phone_e164) DO NOTHING
                        RETURNING id
                        """,
                new MapSqlParameterSource("phone", phone).addValue("now", utc(now)), Long.class)
                .stream().findFirst();
    }

    /** Locks the user row until commit; serialises concurrent sign-ins of one person. */
    public long lockByPhone(String phone) {
        Long id = jdbc.queryForObject("SELECT id FROM app_user WHERE phone_e164 = :phone FOR UPDATE",
                new MapSqlParameterSource("phone", phone), Long.class);
        if (id == null) {
            throw new IllegalStateException("User vanished during sign-in.");
        }
        return id;
    }

    public Optional<UserRow> findById(long id) {
        return jdbc.query("SELECT id, phone_e164, name, email FROM app_user WHERE id = :id",
                new MapSqlParameterSource("id", id), USER).stream().findFirst();
    }

    public Optional<UserRow> updateProfile(long id, String name, String email) {
        return jdbc.query("""
                        UPDATE app_user SET name = :name, email = :email WHERE id = :id
                        RETURNING id, phone_e164, name, email
                        """,
                new MapSqlParameterSource("id", id).addValue("name", name).addValue("email", email), USER)
                .stream().findFirst();
    }

    public List<AddressRow> findAddresses(long userId) {
        return jdbc.query("""
                        SELECT id, label, line1, city, pincode FROM user_address
                        WHERE user_id = :userId ORDER BY created_at, id
                        """,
                new MapSqlParameterSource("userId", userId), ADDRESS);
    }

    public AddressRow insertAddress(long userId, String label, String line1, String city, String pincode,
                                    Instant now) {
        return jdbc.queryForObject("""
                        INSERT INTO user_address (user_id, label, line1, city, pincode, created_at)
                        VALUES (:userId, :label, :line1, :city, :pincode, :now)
                        RETURNING id, label, line1, city, pincode
                        """,
                new MapSqlParameterSource("userId", userId).addValue("label", label).addValue("line1", line1)
                        .addValue("city", city).addValue("pincode", pincode).addValue("now", utc(now)),
                ADDRESS);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}

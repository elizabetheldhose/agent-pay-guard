package io.github.elizabetheldhose.forensic.trust;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.trust.housekeeping.TrustHousekeeping;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The scheduled job's two tasks, run directly (scheduling is off in tests). */
class HousekeepingTest extends TrustTestSupport {
    private static final Instant T0 = Instant.parse("2026-11-10T06:00:00Z");

    @Autowired private TrustHousekeeping housekeeping;

    private User user;
    private TestAgent agent;
    private String mandateId;

    @BeforeEach
    void setUp() throws Exception {
        clock.set(T0);
        product("carrot", "Carrot", 10_000, null, 50, true);
        user = newUser();
        agent = registerAgent(user, "Grocery helper");
        mandateId = simpleMandate(user, agent, 100_000);
        addItem(user.token(), "carrot", 1);
    }

    private long nonceCount() {
        return jdbc.queryForObject("SELECT count(*) FROM used_nonce", Long.class);
    }

    // ---- Nonce purge -------------------------------------------------------------------------

    @Test
    void deletesOnlyNoncesOlderThanTenMinutes() throws Exception {
        Attempt old = attemptFor(mandateId, snapshot(agent));       // 2 nonces at T0
        assertDecision(decide(agent, old), "APPROVED", null);
        clock.set(T0.plus(Duration.ofMinutes(6)));
        snapshot(agent);                                            // 1 nonce at T0 + 6 min
        assertThat(nonceCount()).isEqualTo(3);

        clock.set(T0.plus(Duration.ofMinutes(10)).plusSeconds(1));
        assertThat(housekeeping.purgeNonces()).isEqualTo(2);

        assertThat(nonceCount()).isEqualTo(1);
        assertThat(housekeeping.purgeNonces()).isZero();
    }

    @Test
    void aPurgedNonceStillCannotBeReplayedBecauseItsTimestampIsStale() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent));
        assertDecision(decide(agent, attempt), "APPROVED", null);
        clock.set(T0.plus(Duration.ofMinutes(11)));
        housekeeping.purgeNonces();
        assertThat(nonceCount()).isZero();

        assertDecision(decide(agent, attempt), "REJECTED", "STALE_TIMESTAMP");
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
    }

    @Test
    void retentionShorterThanTwiceTheTimestampWindowIsRefused() {
        assertThatThrownBy(() -> new TrustHousekeeping(null, null, null, clock, Duration.ofMinutes(3)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("nonce-retention");
    }

    // ---- 24-hour expiry of NEEDS_USER attempts -----------------------------------------------

    private JsonNode needsUserAttempt(String key) throws Exception {
        productOf("beans", 10_000, "vegetables", "Verified Market", true);
        jdbc.update("DELETE FROM cart_item");
        addItem(user.token(), "beans", 1);
        HttpResponse<String> response = submit(agent, key, attemptFor(mandateId, snapshot(agent)));
        JsonNode pending = objectMapper.readTree(response.body());
        assertDecision(pending, "NEEDS_USER", "NEW_SELLER");
        return pending;
    }

    @Test
    void justBeforeTwentyFourHoursItCanStillBeApproved() throws Exception {
        String id = needsUserAttempt("key-not-yet-01").get("attemptId").asText();
        clock.set(T0.plus(Duration.ofHours(24)).minusSeconds(1));

        assertThat(housekeeping.expirePendingAttempts()).isZero();
        assertThat(userGet(user, "/api/trust/attempts").get(0).get("expired").asBoolean()).isFalse();
        assertDecision(userPost(user, "/api/trust/attempts/" + id + "/approve", 200), "APPROVED", null);
    }

    @Test
    void afterTwentyFourHoursItShowsAsExpiredAndCannotBeApprovedEvenBeforeTheJobRuns() throws Exception {
        String id = needsUserAttempt("key-expired-01").get("attemptId").asText();
        clock.set(T0.plus(Duration.ofHours(24)));

        JsonNode listed = userGet(user, "/api/trust/attempts").get(0);
        assertThat(listed.get("expired").asBoolean()).isTrue();
        assertThat(listed.get("state").asText()).isEqualTo("EXPIRED");
        assertThat(listed.get("expiresAt").asText()).isEqualTo("2026-11-11T06:00:00Z");
        assertThat(userPost(user, "/api/trust/attempts/" + id + "/approve", 409).get("code").asText())
                .isEqualTo("attempt_expired");
        userPost(user, "/api/trust/attempts/" + id + "/decline", 409);
        assertThat(spent(mandateId)).isZero();
    }

    @Test
    void theJobMarksItExpiredOnceAndLedgersIt() throws Exception {
        JsonNode pending = needsUserAttempt("key-expired-02");
        String id = pending.get("attemptId").asText();
        clock.set(T0.plus(Duration.ofHours(25)));

        assertThat(housekeeping.expirePendingAttempts()).isEqualTo(1);
        assertThat(housekeeping.expirePendingAttempts()).isZero();

        assertThat(jdbc.queryForObject("SELECT state FROM payment_attempt WHERE id = ?::uuid", String.class, id))
                .isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry WHERE type = 'ATTEMPT_EXPIRED'",
                Long.class)).isEqualTo(1);
        assertThat(userGet(user, "/api/trust/ledger/verify").get("valid").asBoolean()).isTrue();
        assertThat(userPost(user, "/api/trust/attempts/" + id + "/approve", 409).get("code").asText())
                .isEqualTo("attempt_expired");
        // Still listed (as expired) so the user sees what they missed, for 7 days.
        assertThat(userGet(user, "/api/trust/attempts").get(0).get("expired").asBoolean()).isTrue();
        clock.set(T0.plus(Duration.ofHours(25)).plus(Duration.ofDays(7)).plusSeconds(1));
        assertThat(userGet(user, "/api/trust/attempts").size()).isZero();
    }

    @Test
    void decidedAttemptsAreNeverExpired() throws Exception {
        String id = needsUserAttempt("key-decided-01").get("attemptId").asText();
        userPost(user, "/api/trust/attempts/" + id + "/decline", 200);
        clock.set(T0.plus(Duration.ofHours(30)));

        assertThat(housekeeping.expirePendingAttempts()).isZero();
        assertThat(jdbc.queryForObject("SELECT state FROM payment_attempt WHERE id = ?::uuid", String.class, id))
                .isEqualTo("REJECTED");
    }
}

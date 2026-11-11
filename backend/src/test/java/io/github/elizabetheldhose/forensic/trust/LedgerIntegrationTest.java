package io.github.elizabetheldhose.forensic.trust;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LedgerIntegrationTest extends TrustTestSupport {
    private User user;

    /** seq 1 AGENT_REGISTERED, 2 MANDATE_CREATED, 3 and 4 ATTEMPT_DECIDED, 5 MANDATE_REVOKED. */
    @BeforeEach
    void fiveEntries() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        user = newUser();
        TestAgent agent = registerAgent(user, "Grocery helper");
        String mandateId = simpleMandate(user, agent, 100_000);
        addItem(user.token(), "carrot", 1);
        decide(agent, attemptFor(mandateId, snapshot(agent)));
        decide(agent, attemptFor(mandateId, snapshot(agent)).withAmount(1));
        // Revoking also cancels the approved payment that had not started: one more ledger entry.
        userPost(user, "/api/trust/mandates/" + mandateId + "/revoke", 200);
    }

    @Test
    void chainVerifies() throws Exception {
        JsonNode verify = userGet(user, "/api/trust/ledger/verify");

        assertThat(verify.get("valid").asBoolean()).isTrue();
        assertThat(verify.get("entries").asLong()).isEqualTo(6);
        assertThat(verify.get("firstBrokenSeq").isNull()).isTrue();
        assertThat(jdbc.queryForList("SELECT type FROM ledger_entry ORDER BY seq", String.class)).containsExactly(
                "AGENT_REGISTERED", "MANDATE_CREATED", "ATTEMPT_DECIDED", "ATTEMPT_DECIDED", "MANDATE_REVOKED",
                "PAYMENT_CANCELLED");
    }

    @Test
    void chainsArePerUser() throws Exception {
        User other = newUser();
        registerAgent(other, "Other helper");

        assertThat(userGet(other, "/api/trust/ledger/verify").get("entries").asLong()).isEqualTo(1);
        assertThat(userGet(user, "/api/trust/ledger/verify").get("entries").asLong()).isEqualTo(6);
        assertThat(userGet(other, "/api/trust/ledger").get(0).get("seq").asLong()).isEqualTo(1);
    }

    @Test
    void tamperedPayloadIsDetectedAtItsSeq() throws Exception {
        withAppendOnlyTriggerDisabled(() -> jdbc.update(
                "UPDATE ledger_entry SET payload_json = replace(payload_json, '\"APPROVED\"', '\"REJECTED\"') "
                        + "WHERE seq = 3"));

        JsonNode verify = userGet(user, "/api/trust/ledger/verify");

        assertThat(verify.get("valid").asBoolean()).isFalse();
        assertThat(verify.get("firstBrokenSeq").asLong()).isEqualTo(3);
    }

    @Test
    void replacedHashIsDetectedAtItsSeq() throws Exception {
        withAppendOnlyTriggerDisabled(() -> jdbc.update(
                "UPDATE ledger_entry SET hash = sha256(hash) WHERE seq = 2"));

        assertThat(userGet(user, "/api/trust/ledger/verify").get("firstBrokenSeq").asLong()).isEqualTo(2);
    }

    @Test
    void removedLastEntryIsDetected() throws Exception {
        withAppendOnlyTriggerDisabled(() -> jdbc.update("DELETE FROM ledger_entry WHERE seq = 6"));

        JsonNode verify = userGet(user, "/api/trust/ledger/verify");

        assertThat(verify.get("valid").asBoolean()).isFalse();
        assertThat(verify.get("firstBrokenSeq").asLong()).isEqualTo(6);
    }

    @Test
    void triggerBlocksUpdateDeleteAndTruncate() {
        for (String sql : List.of("UPDATE ledger_entry SET type = 'X' WHERE seq = 1",
                "DELETE FROM ledger_entry WHERE seq = 1", "TRUNCATE ledger_entry")) {
            assertThatThrownBy(() -> jdbc.execute(sql)).as(sql).isInstanceOf(DataAccessException.class).rootCause()
                    .hasMessageContaining("append-only");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class)).isEqualTo(6);
    }

    @Test
    void snapshotsAreImmutable() {
        for (String sql : List.of("UPDATE cart_snapshot SET total_paise = total_paise",
                "DELETE FROM cart_snapshot_line", "UPDATE cart_snapshot_line SET unit_price_paise = 1")) {
            assertThatThrownBy(() -> jdbc.execute(sql)).as(sql).isInstanceOf(DataAccessException.class).rootCause()
                    .hasMessageContaining("append-only");
        }
    }

    private void withAppendOnlyTriggerDisabled(Runnable change) {
        jdbc.execute("ALTER TABLE ledger_entry DISABLE TRIGGER ledger_entry_append_only");
        try {
            change.run();
        } finally {
            jdbc.execute("ALTER TABLE ledger_entry ENABLE TRIGGER ledger_entry_append_only");
        }
    }
}

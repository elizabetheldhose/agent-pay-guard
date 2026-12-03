package io.github.elizabetheldhose.forensic.demo;

import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The 24-hour cleanup: whole demo users only, and only expired ones. */
class DemoCleanupTest extends DemoTestSupport {
    @Autowired DemoCleanupJob job;
    @Autowired DemoCleanupService cleanup;
    @Autowired LedgerService ledger;
    @Autowired TransactionTemplate transactions;

    /** Every table that holds user data; the catalog and Flyway's own table are not user data. */
    private static final List<String> USER_TABLES = List.of("ledger_entry", "ledger_head", "used_nonce",
            "payment_outbox", "payment_attempt", "cart_snapshot_line", "cart_snapshot", "mandate_period", "mandate",
            "agent_private_key", "agent_key", "assistant_task_event", "assistant_llm_call", "assistant_task_added",
            "assistant_pending_addition", "assistant_task_baseline", "assistant_task", "cart_item", "cart",
            "shopper_session", "user_address", "app_user");

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    private void age(long userId, String interval) {
        jdbc.update("UPDATE app_user SET created_at = now() - ?::interval WHERE id = ?", interval, userId);
    }

    @Test
    void deletesAnExpiredDemoUserCompletelyIncludingTheLedgerAndProcessorCharges() throws Exception {
        String token = startDemoToken();
        long userId = userIdOf(token);
        assertThat(count("ledger_entry")).isPositive();
        assertThat(count("cart_snapshot_line")).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fake_processor.charge", Long.class)).isEqualTo(1);
        age(userId, "25 hours");

        assertThat(job.run()).isEqualTo(1);

        for (String table : USER_TABLES) {
            assertThat(count(table)).as(table).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fake_processor.charge", Long.class)).isZero();
        // The catalog is not user data.
        assertThat(count("product")).isPositive();
    }

    @Test
    void keepsDemoUsersYoungerThanTheTtl() throws Exception {
        long old = userIdOf(startDemoToken());
        long young = userIdOf(startDemoToken());
        age(old, "25 hours");
        age(young, "23 hours");

        assertThat(job.run()).isEqualTo(1);

        assertThat(jdbc.queryForList("SELECT id FROM app_user", Long.class)).containsExactly(young);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry WHERE user_id = ?", Long.class, young))
                .isPositive();
    }

    @Test
    void neverTouchesANonDemoUserEvenAnOldOne() throws Exception {
        long real = jdbc.queryForObject("INSERT INTO app_user (phone_e164, name, is_demo, created_at) "
                + "VALUES ('+919845122107', 'Real shopper', FALSE, now() - interval '30 days') RETURNING id", Long.class);
        transactions.executeWithoutResult(s -> ledger.append(real, "TEST_ENTRY", Map.of("note", "must survive")));
        long demo = userIdOf(startDemoToken());
        age(demo, "25 hours");

        assertThat(job.run()).isEqualTo(1);

        assertThat(jdbc.queryForList("SELECT id FROM app_user", Long.class)).containsExactly(real);
        assertThat(count("ledger_entry")).isEqualTo(1);
        // Asked directly, the service refuses a non-demo id and changes nothing.
        assertThat(cleanup.deleteDemoUser(real)).isFalse();
        assertThat(count("app_user")).isEqualTo(1);
        assertThat(count("ledger_entry")).isEqualTo(1);
    }

    @Test
    void theDatabaseItselfRefusesToDeleteANonDemoUsersLedgerEvenWithTheCleanupFlag() {
        long real = jdbc.queryForObject("INSERT INTO app_user (phone_e164, name, is_demo, created_at) "
                + "VALUES ('+919845122108', 'Real shopper', FALSE, now()) RETURNING id", Long.class);
        transactions.executeWithoutResult(s -> ledger.append(real, "TEST_ENTRY", Map.of("note", "must survive")));

        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT set_config('limely.demo_cleanup', 'on', true)", String.class);
            jdbc.update("DELETE FROM ledger_entry WHERE user_id = ?", real);
        })).isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");
        assertThat(count("ledger_entry")).isEqualTo(1);
    }

    @Test
    void evenForADemoUserOnlyDeletesAreAllowedNotUpdates() throws Exception {
        long demo = userIdOf(startDemoToken());

        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT set_config('limely.demo_cleanup', 'on', true)", String.class);
            jdbc.update("UPDATE ledger_entry SET type = 'TAMPERED' WHERE user_id = ?", demo);
        })).isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");
        // And a delete without the flag is refused as before.
        assertThatThrownBy(() -> jdbc.update("DELETE FROM ledger_entry WHERE user_id = ?", demo))
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");
    }

    @Test
    void aFailedCleanupRollsBackAsAWhole() throws Exception {
        long demo = userIdOf(startDemoToken());
        long before = count("ledger_entry");
        // Make the last statement fail: an extra row that still points at the user.
        jdbc.execute("CREATE TABLE IF NOT EXISTS demo_cleanup_blocker (user_id BIGINT REFERENCES app_user(id))");
        jdbc.update("INSERT INTO demo_cleanup_blocker VALUES (?)", demo);
        try {
            assertThatThrownBy(() -> cleanup.deleteDemoUser(demo)).isInstanceOf(DataAccessException.class);
            assertThat(count("ledger_entry")).as("nothing half-deleted").isEqualTo(before);
            assertThat(count("app_user")).isEqualTo(1);
        } finally {
            jdbc.execute("DROP TABLE demo_cleanup_blocker");
        }
    }
}

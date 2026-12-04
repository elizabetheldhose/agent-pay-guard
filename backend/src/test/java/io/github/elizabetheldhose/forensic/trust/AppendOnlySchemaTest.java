package io.github.elizabetheldhose.forensic.trust;

import io.github.elizabetheldhose.forensic.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The shared schema, which every non-demo profile runs, has NO deletion exception: the demo's cleanup exception lives
 * only in the demo-only Flyway location ({@code db/migration-demo}).
 */
class AppendOnlySchemaTest extends IntegrationTestSupport {
    @Autowired TransactionTemplate transactions;

    @Test
    void theTriggerFunctionHasNoDemoOrCleanupException() {
        String definition = jdbc.queryForObject("SELECT pg_get_functiondef('trust_reject_change'::regproc)",
                String.class);

        assertThat(definition).doesNotContainIgnoringCase("demo").doesNotContainIgnoringCase("current_setting")
                .doesNotContainIgnoringCase("is_demo");
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE version IS NOT NULL",
                String.class)).doesNotContain("1000");
        assertThat(jdbc.queryForList("SELECT script FROM flyway_schema_history", String.class))
                .noneMatch(script -> script.contains("demo_cleanup"));
    }

    @Test
    void aDeleteIsRefusedForEveryoneEvenWithTheCleanupSettingAndEvenForADemoFlaggedUser() {
        long user = jdbc.queryForObject("INSERT INTO app_user (phone_e164, name, is_demo) "
                + "VALUES (NULL, 'Flagged', TRUE) RETURNING id", Long.class);
        jdbc.update("INSERT INTO ledger_head (user_id, last_seq, last_hash) VALUES (?, 1, decode(repeat('00', 32), 'hex'))",
                user);
        jdbc.update("INSERT INTO ledger_entry (user_id, seq, type, payload_json, prev_hash, hash, created_at) "
                + "VALUES (?, 1, 'T', '{}', decode(repeat('00', 32), 'hex'), decode(repeat('01', 32), 'hex'), now())", user);

        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT set_config('limely.demo_cleanup', 'on', true)", String.class);
            jdbc.update("DELETE FROM ledger_entry WHERE user_id = ?", user);
        })).isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class)).isEqualTo(1);
    }

    @Test
    void aPhoneIsStillRequiredForEveryNonDemoUser() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO app_user (phone_e164, is_demo) VALUES (NULL, FALSE)"))
                .isInstanceOf(DataAccessException.class);
        List<String> noPhone = jdbc.queryForList("SELECT 'x' FROM app_user WHERE phone_e164 IS NULL AND NOT is_demo",
                String.class);
        assertThat(noPhone).isEmpty();
    }
}

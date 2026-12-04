package io.github.elizabetheldhose.forensic.demo;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Deletes one demo user and everything that belongs to that user, in one transaction.
 *
 * <p><strong>It never touches a non-demo user.</strong> Three independent layers: the user row is locked with
 * {@code WHERE is_demo} and nothing is deleted if that finds no row; every statement is keyed on that one user id;
 * and the only database exception to the append-only ledger/snapshot triggers (the demo-only migration) allows a
 * DELETE only for a row whose owner has {@code is_demo}. The transaction-local {@code limely.demo_cleanup} flag that
 * enables the exception is set here and nowhere else.</p>
 *
 * <p><strong>Order</strong>, children before parents, so foreign keys and the triggers' owner lookups hold:
 * processor charges, assistant task rows and then the tasks, payment outbox and attempts, replay nonces, snapshot
 * lines then snapshots, mandate periods then mandates, agent private keys then agent keys, ledger entries then the
 * ledger head, and last the user (the cart, its items, sessions and addresses go with it by {@code ON DELETE
 * CASCADE}). The ledger and snapshots must go while the user row still exists, because the trigger looks the owner
 * up there.</p>
 */
@Slf4j
@Service
@Profile("demo")
public class DemoCleanupService {
    private static final List<String> STATEMENTS = List.of(
            // The fake processor's charges for this user's payments (same database, own schema).
            "DELETE FROM fake_processor.charge WHERE key IN (SELECT o.processor_key FROM payment_outbox o "
                    + "JOIN payment_attempt a ON a.id = o.attempt_id WHERE a.user_id = :u)",
            "DELETE FROM assistant_task_event WHERE task_id IN (SELECT id FROM assistant_task WHERE user_id = :u)",
            "DELETE FROM assistant_llm_call WHERE task_id IN (SELECT id FROM assistant_task WHERE user_id = :u)",
            "DELETE FROM assistant_task_added WHERE task_id IN (SELECT id FROM assistant_task WHERE user_id = :u)",
            "DELETE FROM assistant_pending_addition WHERE task_id IN (SELECT id FROM assistant_task WHERE user_id = :u)",
            "DELETE FROM assistant_task_baseline WHERE task_id IN (SELECT id FROM assistant_task WHERE user_id = :u)",
            "DELETE FROM assistant_task WHERE user_id = :u",
            "DELETE FROM payment_outbox WHERE attempt_id IN (SELECT id FROM payment_attempt WHERE user_id = :u)",
            "DELETE FROM payment_attempt WHERE user_id = :u",
            "DELETE FROM used_nonce WHERE agent_id IN (SELECT agent_id FROM agent_key WHERE user_id = :u)",
            "DELETE FROM cart_snapshot_line WHERE snapshot_id IN (SELECT id FROM cart_snapshot WHERE user_id = :u)",
            "DELETE FROM cart_snapshot WHERE user_id = :u",
            "DELETE FROM mandate_period WHERE mandate_id IN (SELECT id FROM mandate WHERE user_id = :u)",
            "DELETE FROM mandate WHERE user_id = :u",
            "DELETE FROM agent_private_key WHERE agent_id IN (SELECT agent_id FROM agent_key WHERE user_id = :u)",
            "DELETE FROM agent_key WHERE user_id = :u",
            "DELETE FROM ledger_entry WHERE user_id = :u",
            "DELETE FROM ledger_head WHERE user_id = :u");

    private final NamedParameterJdbcTemplate jdbc;

    public DemoCleanupService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** @return false when the id is not a demo user (nothing was changed) */
    @Transactional
    public boolean deleteDemoUser(long userId) {
        MapSqlParameterSource params = new MapSqlParameterSource("u", userId);
        List<Long> locked = jdbc.queryForList("SELECT id FROM app_user WHERE id = :u AND is_demo FOR UPDATE",
                params, Long.class);
        if (locked.isEmpty()) {
            return false;
        }
        // Transaction-local (is_local = true): gone at commit or rollback.
        jdbc.queryForObject("SELECT set_config('limely.demo_cleanup', 'on', true)", params, String.class);
        for (String statement : STATEMENTS) {
            jdbc.update(statement, params);
        }
        return jdbc.update("DELETE FROM app_user WHERE id = :u AND is_demo", params) == 1;
    }
}

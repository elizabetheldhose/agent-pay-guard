package io.github.elizabetheldhose.forensic.assistant.task;

import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/** Writes assistant entries to the user's tamper-evident ledger, one transaction per entry. */
@Service
public class AssistantLedger {
    private final LedgerService ledger;

    public AssistantLedger(LedgerService ledger) {
        this.ledger = ledger;
    }

    @Transactional
    public void append(long userId, String type, Map<String, ?> payload) {
        ledger.append(userId, type, payload);
    }
}

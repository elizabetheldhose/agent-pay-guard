package io.github.elizabetheldhose.forensic.trust.mandate;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import io.github.elizabetheldhose.forensic.trust.crypto.UtcMicros;
import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Revoking an agent: its key stops verifying (gate check 1 needs an ACTIVE key) and every
 * ACTIVE mandate of the agent is revoked in the same transaction, so approving a waiting
 * NEEDS_USER attempt of that agent also fails (check 4).
 *
 * <p>Lock order: agent_key (UPDATE) → mandate (UPDATE) → ledger_head. A gate run that already
 * holds a mandate FOR SHARE finishes first; one that starts later sees the mandate REVOKED.</p>
 */
@Service
public class AgentRevocationService {
    private final AgentService agents;
    private final MandateRepository mandates;
    private final LedgerService ledger;
    private final Clock clock;

    public AgentRevocationService(AgentService agents, MandateRepository mandates, LedgerService ledger, Clock clock) {
        this.agents = agents;
        this.mandates = mandates;
        this.ledger = ledger;
        this.clock = clock;
    }

    @Transactional
    public Agent revoke(long userId, UUID agentId) {
        Instant now = UtcMicros.truncate(clock.instant());
        Agent agent = agents.markRevoked(agentId, userId, now).orElseThrow(() -> {
            boolean owned = agents.find(agentId).filter(a -> a.userId() == userId).isPresent();
            return owned ? TrustProblem.conflict("agent_not_active", "This agent is already revoked.")
                    : TrustProblem.notFound("Agent");
        });
        List<UUID> revokedMandates = mandates.revokeAllForAgent(agentId, now);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agentId.toString());
        payload.put("revokedAt", now.toString());
        payload.put("revokedMandateIds", revokedMandates.stream().map(UUID::toString).toList());
        ledger.append(userId, "AGENT_REVOKED", payload);
        for (UUID mandateId : revokedMandates) {
            Map<String, Object> mandatePayload = new LinkedHashMap<>();
            mandatePayload.put("mandateId", mandateId.toString());
            mandatePayload.put("reason", "AGENT_REVOKED");
            mandatePayload.put("revokedAt", now.toString());
            ledger.append(userId, "MANDATE_REVOKED", mandatePayload);
        }
        return agent;
    }
}

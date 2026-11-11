package io.github.elizabetheldhose.forensic.trust.controller;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.agent.AgentRequestAuth;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import io.github.elizabetheldhose.forensic.trust.attempt.AuthorizationGate;
import io.github.elizabetheldhose.forensic.trust.attempt.AuthorizationGate.GateResult;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AgentAttemptStatusDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AttemptRequest;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AttemptResponse;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotRequest;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentQueryService;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.UUID;

/**
 * Endpoints called by AI agents. They authenticate ONLY by Ed25519 signature (X-Agent-Id +
 * X-Signature) and never read the session cookie, which is why {@code OriginCheckFilter}
 * exempts exactly these two POST paths. The status read is a GET, which the Origin check never touches.
 */
@RestController
@RequestMapping("/api/trust")
public class TrustAgentController {
    private final SnapshotService snapshots;
    private final AuthorizationGate gate;
    private final AgentRequestAuth auth;
    private final PaymentQueryService payments;
    private final Clock clock;

    public TrustAgentController(SnapshotService snapshots, AuthorizationGate gate, AgentRequestAuth auth,
                                PaymentQueryService payments, Clock clock) {
        this.snapshots = snapshots;
        this.gate = gate;
        this.auth = auth;
        this.payments = payments;
        this.clock = clock;
    }

    @PostMapping("/cart-snapshots")
    public ResponseEntity<SnapshotDto> snapshot(
            @RequestHeader(value = "X-Agent-Id", required = false) String agentId,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestBody SnapshotRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(snapshots.create(agentId, signature, body));
    }

    @PostMapping("/attempts")
    public ResponseEntity<AttemptResponse> attempt(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-Agent-Id", required = false) String agentId,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestBody AttemptRequest body) {
        GateResult result = gate.submit(idempotencyKey, agentId, signature, body);
        return ResponseEntity.status(result.status()).cacheControl(CacheControl.noStore()).body(result.body());
    }

    /**
     * The status of one of the agent's own attempts. The agent signs
     * {@code limely-attempt-status-v1\nattemptId=<uuid>\ntimestamp=<unix seconds>} and sends the
     * timestamp in {@code X-Timestamp}. Read-only, so no nonce; the timestamp must be within 2 minutes.
     * An attempt that does not exist or belongs to another agent is a plain 404.
     */
    @GetMapping("/agent/attempts/{id}")
    public ResponseEntity<AgentAttemptStatusDto> status(
            @PathVariable UUID id,
            @RequestHeader(value = "X-Agent-Id", required = false) String agentId,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestHeader(value = "X-Timestamp", required = false) Long timestamp) {
        if (timestamp == null) {
            throw TrustProblem.badRequest("X-Timestamp (Unix seconds) is required.");
        }
        Agent agent = auth.verify(agentId, statusCanonical(id, timestamp), signature)
                .orElseThrow(() -> TrustProblem.unauthorizedAgent("SIGNATURE", "The agent signature is not valid."));
        if (!AgentRequestAuth.fresh(timestamp, clock.instant())) {
            throw TrustProblem.unauthorizedAgent("STALE_TIMESTAMP",
                    "The request timestamp is more than 2 minutes from server time.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(payments.forAgent(agent.agentId(), id).orElseThrow(() -> TrustProblem.notFound("Attempt")));
    }

    public static String statusCanonical(UUID attemptId, long timestamp) {
        return "limely-attempt-status-v1\nattemptId=" + attemptId + "\ntimestamp=" + timestamp;
    }
}

package io.github.elizabetheldhose.forensic.trust.controller;

import io.github.elizabetheldhose.forensic.trust.attempt.AuthorizationGate;
import io.github.elizabetheldhose.forensic.trust.attempt.AuthorizationGate.GateResult;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AttemptRequest;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AttemptResponse;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotRequest;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Endpoints called by AI agents. They authenticate ONLY by Ed25519 signature (X-Agent-Id +
 * X-Signature) and never read the session cookie, which is why {@code OriginCheckFilter}
 * exempts exactly these two paths.
 */
@RestController
@RequestMapping("/api/trust")
public class TrustAgentController {
    private final SnapshotService snapshots;
    private final AuthorizationGate gate;

    public TrustAgentController(SnapshotService snapshots, AuthorizationGate gate) {
        this.snapshots = snapshots;
        this.gate = gate;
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
}

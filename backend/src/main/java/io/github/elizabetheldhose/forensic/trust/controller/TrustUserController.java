package io.github.elizabetheldhose.forensic.trust.controller;

import io.github.elizabetheldhose.forensic.auth.service.NotSignedInException;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;
import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import io.github.elizabetheldhose.forensic.trust.attempt.AttemptApprovalService;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AgentDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AttemptResponse;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.ConsentPreview;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.LedgerEntryDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.LedgerVerifyDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.MandateDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.MandateRequest;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.PaymentDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.PendingAttemptDto;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentQueryService;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.RegisterAgentRequest;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SellerDto;
import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService;
import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService.Verification;
import io.github.elizabetheldhose.forensic.trust.mandate.AgentRevocationService;
import io.github.elizabetheldhose.forensic.trust.mandate.MandateService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * InstantTrust endpoints for the signed-in shopper (session cookie + Origin check). Guests get
 * 401. Agents never call these; their endpoints are in {@link TrustAgentController}.
 */
@RestController
@RequestMapping("/api/trust")
public class TrustUserController {
    private final ShopperSessionService sessions;
    private final AgentService agents;
    private final AgentRevocationService agentRevocation;
    private final MandateService mandates;
    private final AttemptApprovalService approvals;
    private final LedgerService ledger;
    private final PaymentQueryService payments;
    private final JdbcTemplate jdbc;

    public TrustUserController(ShopperSessionService sessions, AgentService agents,
                               AgentRevocationService agentRevocation, MandateService mandates,
                               AttemptApprovalService approvals, LedgerService ledger, PaymentQueryService payments,
                               JdbcTemplate jdbc) {
        this.sessions = sessions;
        this.agents = agents;
        this.agentRevocation = agentRevocation;
        this.mandates = mandates;
        this.approvals = approvals;
        this.ledger = ledger;
        this.payments = payments;
        this.jdbc = jdbc;
    }

    // ---- Agents ------------------------------------------------------------------------------

    @PostMapping("/agents")
    public ResponseEntity<AgentDto> registerAgent(@RequestBody RegisterAgentRequest body, HttpServletRequest request) {
        return created(toDto(agents.register(userId(request), body.name(), body.publicKey())));
    }

    @GetMapping("/agents")
    public ResponseEntity<List<AgentDto>> listAgents(HttpServletRequest request) {
        return ok(agents.list(userId(request)).stream().map(TrustUserController::toDto).toList());
    }

    /** Revokes the agent's key and all of its active limits. */
    @PostMapping("/agents/{id}/revoke")
    public ResponseEntity<AgentDto> revokeAgent(@PathVariable UUID id, HttpServletRequest request) {
        return ok(toDto(agentRevocation.revoke(userId(request), id)));
    }

    @GetMapping("/sellers")
    public ResponseEntity<List<SellerDto>> sellers(HttpServletRequest request) {
        userId(request);
        return ok(jdbc.query("SELECT id, name, verified FROM seller ORDER BY id",
                (rs, n) -> new SellerDto(rs.getLong("id"), rs.getString("name"), rs.getBoolean("verified"))));
    }

    // ---- Mandates ----------------------------------------------------------------------------

    @PostMapping("/mandates/preview")
    public ResponseEntity<ConsentPreview> preview(@RequestBody MandateRequest body, HttpServletRequest request) {
        return ok(mandates.preview(userId(request), body));
    }

    @PostMapping("/mandates")
    public ResponseEntity<MandateDto> createMandate(@RequestBody MandateRequest body, HttpServletRequest request) {
        return created(mandates.create(userId(request), body));
    }

    @GetMapping("/mandates")
    public ResponseEntity<List<MandateDto>> listMandates(HttpServletRequest request) {
        return ok(mandates.list(userId(request)));
    }

    @PostMapping("/mandates/{id}/revoke")
    public ResponseEntity<MandateDto> revoke(@PathVariable UUID id, HttpServletRequest request) {
        return ok(mandates.revoke(userId(request), id));
    }

    // ---- Attempts waiting for the user -------------------------------------------------------

    @GetMapping("/attempts")
    public ResponseEntity<List<PendingAttemptDto>> attempts(@RequestParam(defaultValue = "NEEDS_USER") String state,
                                                            HttpServletRequest request) {
        if (!"NEEDS_USER".equals(state)) {
            throw TrustProblem.badRequest("Only state=NEEDS_USER can be listed.");
        }
        return ok(approvals.pending(userId(request)));
    }

    @PostMapping("/attempts/{id}/approve")
    public ResponseEntity<AttemptResponse> approve(@PathVariable UUID id, HttpServletRequest request) {
        return ok(approvals.approve(userId(request), id));
    }

    @PostMapping("/attempts/{id}/decline")
    public ResponseEntity<AttemptResponse> decline(@PathVariable UUID id, HttpServletRequest request) {
        return ok(approvals.decline(userId(request), id));
    }

    // ---- Payments ----------------------------------------------------------------------------

    /** The user's recent approved attempts and what happened to the money (paying, paid, failed...). */
    @GetMapping("/payments")
    public ResponseEntity<List<PaymentDto>> payments(@RequestParam(defaultValue = "20") int limit,
                                                     HttpServletRequest request) {
        return ok(payments.recent(userId(request), Math.max(1, Math.min(limit, 50))));
    }

    // ---- Ledger ------------------------------------------------------------------------------

    @GetMapping("/ledger")
    public ResponseEntity<List<LedgerEntryDto>> ledger(@RequestParam(defaultValue = "20") int limit,
                                                       HttpServletRequest request) {
        int bounded = Math.max(1, Math.min(limit, 100));
        return ok(ledger.recent(userId(request), bounded).stream()
                .map(e -> new LedgerEntryDto(e.seq(), e.type(), e.payloadJson(), e.hashHex(), e.createdAt())).toList());
    }

    @GetMapping("/ledger/verify")
    public ResponseEntity<LedgerVerifyDto> verify(HttpServletRequest request) {
        Verification v = ledger.verify(userId(request));
        return ok(new LedgerVerifyDto(v.valid(), v.entries(), v.firstBrokenSeq()));
    }

    private long userId(HttpServletRequest request) {
        return sessions.lookup(request).userId().orElseThrow(NotSignedInException::new);
    }

    private static AgentDto toDto(Agent agent) {
        return new AgentDto(agent.agentId(), agent.name(), agent.status(),
                Hashing.hex(Hashing.sha256(agent.publicKey())), agent.createdAt(), agent.revokedAt(), agent.managed());
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static <T> ResponseEntity<T> created(T body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(body);
    }
}

package io.github.elizabetheldhose.forensic.trust.controller;

import io.github.elizabetheldhose.forensic.auth.service.NotSignedInException;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;
import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.payment.ManualResolveSwitch;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentResultService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * DEV/ADMIN ONLY. Settles the signed-in user's own MANUAL_REVIEW payment. Works only when
 * {@code limely.payments.manual-resolve.enabled=true} (default false; the dev profile turns it on); with the
 * flag off every call answers 404 before anything else is checked. Not used by the frontend.
 *
 * <p>Resolving to SUCCEEDED asserts that the money moved, which only a person who has checked the processor
 * can know. In a real system this needs an operator role; here the payment's own user is allowed so the
 * flow can be exercised end to end locally. The change is written through {@link PaymentResultService}
 * and recorded in the user's ledger.</p>
 */
@RestController
@RequestMapping("/api/trust/payments")
public class ManualResolveController {
    private static final int NOTE_MAX = 200;

    public record ResolveRequest(String result, String note) {}

    public record ResolveResponse(UUID attemptId, String executionState) {}

    private final ShopperSessionService sessions;
    private final PaymentResultService results;
    private final ManualResolveSwitch enabled;
    /** The demo and prod profiles never allow it, whatever the switch says: a second layer behind the startup guard. */
    private final boolean hostedProfile;

    public ManualResolveController(ShopperSessionService sessions, PaymentResultService results,
                                   ManualResolveSwitch enabled, org.springframework.core.env.Environment environment) {
        this.sessions = sessions;
        this.results = results;
        this.enabled = enabled;
        this.hostedProfile = io.github.elizabetheldhose.forensic.config.DeploymentGuard.hosted(environment);
    }

    @PostMapping("/{id}/resolve")
    public ResponseEntity<ResolveResponse> resolve(@PathVariable UUID id, @RequestBody ResolveRequest body,
                                                   HttpServletRequest request) {
        if (hostedProfile || !enabled.enabled()) {
            throw TrustProblem.notFound("Route");
        }
        long userId = sessions.lookup(request).userId().orElseThrow(NotSignedInException::new);
        if (body == null || body.result() == null
                || !("SUCCEEDED".equals(body.result()) || "FAILED".equals(body.result()))) {
            throw TrustProblem.badRequest("result must be SUCCEEDED or FAILED.");
        }
        String note = body.note() == null ? "" : body.note().strip();
        if (note.length() > NOTE_MAX) {
            throw TrustProblem.badRequest("note must be at most " + NOTE_MAX + " characters.");
        }
        results.resolveManualReview(userId, id, body.result(), note);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ResolveResponse(id, body.result()));
    }
}

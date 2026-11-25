package io.github.elizabetheldhose.forensic.trust.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Request and response bodies of the InstantTrust API. Money is always integer paise. */
public final class TrustDtos {
    private TrustDtos() {
    }

    // ---- Agents ----------------------------------------------------------------------------

    public record RegisterAgentRequest(String name, String publicKey) {}

    public record AgentDto(UUID agentId, String name, String status, String publicKeySha256, Instant createdAt,
                           Instant revokedAt, boolean managed) {}

    public record SellerDto(long id, String name, boolean verified) {}

    // ---- Mandates --------------------------------------------------------------------------

    /** Body of preview and create; {@code consentHash} is required by create only. */
    public record MandateRequest(UUID agentId, Long weeklyLimitPaise, Long perOrderLimitPaise, Long askAbovePaise,
                                 List<String> allowedCategories, List<Long> allowedSellerIds,
                                 Boolean newSellerRequiresApproval, Integer validityDays, String consentHash) {}

    public record ConsentPreview(String consentText, String consentHash) {}

    public record WeekDto(LocalDate periodStart, long spentPaise, long remainingPaise) {}

    public record MandateDto(UUID id, UUID agentId, String agentName, String status, String currency,
                             long weeklyLimitPaise, long perOrderLimitPaise, long askAbovePaise,
                             List<String> allowedCategories, List<Long> allowedSellerIds,
                             boolean newSellerRequiresApproval, Instant validFrom, Instant validUntil,
                             Instant approvedAt, Instant revokedAt, String consentText, String consentHash,
                             WeekDto thisWeek) {}

    // ---- Snapshots -------------------------------------------------------------------------

    /**
     * {@code lines} is optional. Absent: the whole cart is frozen (the signed v1 request). Present: only these
     * quantities are frozen (the signed v2 request), which can only narrow what a payment covers.
     */
    public record SnapshotRequest(String nonce, Long timestamp, List<SnapshotLineRequest> lines) {}

    public record SnapshotLineRequest(String slug, Integer quantity) {}

    public record SnapshotLineDto(long productId, String productSlug, String productName, long sellerId,
                                  String categorySlug, int quantity, int unitPricePaise, long lineTotalPaise) {}

    public record SnapshotDto(UUID snapshotId, String snapshotHash, String currency, List<SnapshotLineDto> lines,
                              long itemTotalPaise, long deliveryFeePaise, long handlingFeePaise, long totalPaise,
                              Instant createdAt) {}

    // ---- Attempts --------------------------------------------------------------------------

    public record AttemptRequest(String mandateId, String snapshotId, String snapshotHash, Long amountPaise,
                                 String currency, String nonce, Long timestamp) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AttemptResponse(UUID attemptId, String state, String failedCheck, String reason,
                                  Long remainingThisWeekPaise) {}

    /** A NEEDS_USER attempt; {@code expired} once {@code expiresAt} has passed (it can no longer be approved). */
    public record PendingAttemptDto(UUID attemptId, UUID mandateId, String agentName, long amountPaise,
                                    String state, boolean expired, String failedCheck, String reason,
                                    List<SnapshotLineDto> lines, Instant createdAt, Instant expiresAt) {}

    // ---- Payments --------------------------------------------------------------------------

    /**
     * An APPROVED attempt and what happened to the money. {@code executionState} is PENDING,
     * EXECUTING, UNKNOWN, SUCCEEDED, FAILED, MANUAL_REVIEW or CANCELLED. {@code reservedPeriodStart}
     * is the week whose budget was reserved (and is returned to on FAILED or CANCELLED).
     */
    public record PaymentDto(UUID attemptId, String agentName, long amountPaise, String executionState,
                             LocalDate reservedPeriodStart, Instant createdAt, Instant executedAt) {}

    /** What an agent sees about one of its own attempts: the gate decision plus the payment's progress. */
    public record AgentAttemptStatusDto(UUID attemptId, String state, String executionState, String failedCheck,
                                        String reason) {}

    // ---- Ledger ----------------------------------------------------------------------------

    public record LedgerEntryDto(long seq, String type, String payloadJson, String hash, Instant createdAt) {}

    public record LedgerVerifyDto(boolean valid, long entries, Long firstBrokenSeq) {}
}

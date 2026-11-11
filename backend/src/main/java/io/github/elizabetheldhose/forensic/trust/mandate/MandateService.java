package io.github.elizabetheldhose.forensic.trust.mandate;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.crypto.IstWeek;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.ConsentPreview;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.MandateDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.MandateRequest;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.WeekDto;
import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService;
import io.github.elizabetheldhose.forensic.trust.mandate.MandateRepository.MandateRow;
import io.github.elizabetheldhose.forensic.trust.mandate.MandateRepository.NewMandate;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentCancellationService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Mandates: what a user allows one agent to spend. Creation is a two-step handshake: the client
 * previews the server-written consent text, shows it, and creates the mandate with its SHA-256.
 * The server re-derives the text and refuses a hash that does not match, so the stored
 * {@code consent_text} is exactly what the user saw.
 */
@Service
public class MandateService {
    /** Upper bound on any limit: ₹1,00,000 per week. */
    public static final long MAX_WEEKLY_PAISE = 10_000_000L;
    private static final Set<Integer> VALIDITY_DAYS = Set.of(7, 30);
    private static final Pattern SLUG = Pattern.compile("^[a-z0-9-]{1,80}$");
    private static final Pattern HASH_HEX = Pattern.compile("^[0-9a-f]{64}$");

    private final MandateRepository mandates;
    private final AgentService agents;
    private final LedgerService ledger;
    private final PaymentCancellationService cancellations;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public MandateService(MandateRepository mandates, AgentService agents, LedgerService ledger,
                          PaymentCancellationService cancellations, NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.mandates = mandates;
        this.agents = agents;
        this.ledger = ledger;
        this.cancellations = cancellations;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Validated mandate terms with the names the consent text uses. */
    private record Terms(UUID agentId, long weekly, long perOrder, long askAbove, List<String> categories,
                         List<Long> sellers, boolean newSellerRequiresApproval, int validityDays,
                         ConsentText.Terms consent) {}

    @Transactional(readOnly = true)
    public ConsentPreview preview(long userId, MandateRequest request) {
        Terms terms = validate(userId, request, ownedAgent(userId, request.agentId()));
        String text = ConsentText.build(terms.consent());
        return new ConsentPreview(text, Hashing.hex(ConsentText.hash(text)));
    }

    @Transactional
    public MandateDto create(long userId, MandateRequest request) {
        if (request.agentId() == null) {
            throw TrustProblem.badRequest("agentId is required.");
        }
        // Lock order: agent_key → mandate → ledger_head. The agent lock serialises creations, so
        // the "one live mandate per agent" rule cannot be raced.
        Agent agent = agents.lock(request.agentId()).filter(a -> a.userId() == userId)
                .orElseThrow(() -> TrustProblem.notFound("Agent"));
        Terms terms = validate(userId, request, agent);
        String hash = request.consentHash() == null ? "" : request.consentHash().trim().toLowerCase();
        if (!HASH_HEX.matcher(hash).matches()) {
            throw TrustProblem.badRequest("consentHash must be the 64-character hex SHA-256 from the preview.");
        }
        if (!agent.active()) {
            throw TrustProblem.conflict("agent_inactive", "This agent's key is no longer active.");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (mandates.hasLiveMandate(agent.agentId(), now)) {
            throw TrustProblem.conflict("mandate_exists",
                    "This agent already has active limits. Revoke them before approving new ones.");
        }
        String text = ConsentText.build(terms.consent());
        byte[] consentHash = ConsentText.hash(text);
        if (!Hashing.same(consentHash, HexFormat.of().parseHex(hash))) {
            throw TrustProblem.conflict("consent_changed",
                    "The limits changed since you reviewed them. Review the summary again and approve it.");
        }
        MandateRow row = mandates.insert(new NewMandate(userId, agent.agentId(), terms.perOrder(), terms.weekly(),
                terms.askAbove(), terms.categories(), terms.sellers(), terms.newSellerRequiresApproval(), now,
                now.plus(Duration.ofDays(terms.validityDays())), text, consentHash, now));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mandateId", row.id().toString());
        payload.put("agentId", row.agentId().toString());
        payload.put("currency", row.currency());
        payload.put("weeklyLimitPaise", row.weeklyLimitPaise());
        payload.put("perOrderLimitPaise", row.perOrderLimitPaise());
        payload.put("askAbovePaise", row.askAbovePaise());
        payload.put("allowedCategories", row.allowedCategories());
        payload.put("allowedSellerIds", row.allowedSellerIds());
        payload.put("newSellerRequiresApproval", row.newSellerRequiresApproval());
        payload.put("validFrom", row.validFrom().toString());
        payload.put("validUntil", row.validUntil().toString());
        payload.put("consentHash", Hashing.hex(row.consentHash()));
        ledger.append(userId, "MANDATE_CREATED", payload);
        return toDto(row, now);
    }

    @Transactional(readOnly = true)
    public List<MandateDto> list(long userId) {
        Instant now = clock.instant();
        return mandates.listByUser(userId).stream().map(row -> toDto(row, now)).toList();
    }

    @Transactional
    public MandateDto revoke(long userId, UUID mandateId) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        // Lock order: mandate (row lock taken by the UPDATE) → ledger_head.
        if (!mandates.revoke(mandateId, userId, now)) {
            MandateRow existing = mandates.find(mandateId).filter(m -> m.userId() == userId)
                    .orElseThrow(() -> TrustProblem.notFound("Mandate"));
            throw TrustProblem.conflict("mandate_not_active", "These limits are already " +
                    existing.effectiveStatus(now).toLowerCase() + ".");
        }
        MandateRow row = mandates.find(mandateId).orElseThrow();
        // Payments approved under these limits that have not started yet are cancelled in this same
        // transaction (their budget goes back). All locks first, then the ledger entries.
        List<PaymentCancellationService.Cancelled> cancelled =
                cancellations.cancelPendingForMandate(mandateId, "MANDATE_REVOKED");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mandateId", mandateId.toString());
        payload.put("revokedAt", row.revokedAt().toString());
        ledger.append(userId, "MANDATE_REVOKED", payload);
        cancellations.record(cancelled);
        return toDto(row, now);
    }

    public MandateDto toDto(MandateRow row, Instant now) {
        LocalDate week = IstWeek.periodStart(now);
        long spent = mandates.spent(row.id(), week);
        return new MandateDto(row.id(), row.agentId(), row.agentName(), row.effectiveStatus(now), row.currency(),
                row.weeklyLimitPaise(), row.perOrderLimitPaise(), row.askAbovePaise(), row.allowedCategories(),
                row.allowedSellerIds(), row.newSellerRequiresApproval(), row.validFrom(), row.validUntil(),
                row.approvedAt(), row.revokedAt(), row.consentText(), Hashing.hex(row.consentHash()),
                new WeekDto(week, spent, Math.max(0, row.weeklyLimitPaise() - spent)));
    }

    private Agent ownedAgent(long userId, UUID agentId) {
        if (agentId == null) {
            throw TrustProblem.badRequest("agentId is required.");
        }
        return agents.find(agentId).filter(a -> a.userId() == userId)
                .orElseThrow(() -> TrustProblem.notFound("Agent"));
    }

    private Terms validate(long userId, MandateRequest r, Agent agent) {
        long weekly = required(r.weeklyLimitPaise(), "weeklyLimitPaise");
        long perOrder = required(r.perOrderLimitPaise(), "perOrderLimitPaise");
        long askAbove = required(r.askAbovePaise(), "askAbovePaise");
        if (weekly <= 0 || weekly > MAX_WEEKLY_PAISE) {
            throw TrustProblem.badRequest("weeklyLimitPaise must be between 1 and " + MAX_WEEKLY_PAISE + ".");
        }
        if (perOrder <= 0 || perOrder > weekly) {
            throw TrustProblem.badRequest("perOrderLimitPaise must be at least 1 and at most the weekly limit.");
        }
        if (askAbove < 0 || askAbove > perOrder) {
            throw TrustProblem.badRequest("askAbovePaise must be between 0 and the per-order limit.");
        }
        if (r.validityDays() == null || !VALIDITY_DAYS.contains(r.validityDays())) {
            throw TrustProblem.badRequest("validityDays must be 7 or 30.");
        }
        if (r.newSellerRequiresApproval() == null) {
            throw TrustProblem.badRequest("newSellerRequiresApproval is required.");
        }

        if (r.allowedCategories() == null || r.allowedCategories().isEmpty() || r.allowedCategories().size() > 20) {
            throw TrustProblem.badRequest("allowedCategories must list 1 to 20 category slugs.");
        }
        Set<String> slugs = new LinkedHashSet<>();
        for (String slug : r.allowedCategories()) {
            if (slug == null || !SLUG.matcher(slug).matches()) {
                throw TrustProblem.badRequest("allowedCategories contains an invalid slug.");
            }
            slugs.add(slug);
        }
        // Stored and shown in catalog order, so the same choice always yields the same text.
        List<Map<String, Object>> categories = jdbc.queryForList(
                "SELECT slug, name FROM category WHERE slug IN (:slugs) ORDER BY sort_order, slug",
                new MapSqlParameterSource("slugs", slugs));
        if (categories.size() != slugs.size()) {
            throw TrustProblem.badRequest("allowedCategories contains an unknown category.");
        }

        List<Long> requestedSellers = r.allowedSellerIds() == null ? List.of() : r.allowedSellerIds();
        if (requestedSellers.size() > 50 || requestedSellers.stream().anyMatch(id -> id == null || id <= 0)) {
            throw TrustProblem.badRequest("allowedSellerIds must list at most 50 seller ids.");
        }
        Set<Long> sellerIds = new LinkedHashSet<>(requestedSellers);
        List<Map<String, Object>> sellers = sellerIds.isEmpty() ? List.of() : jdbc.queryForList(
                "SELECT id, name, verified FROM seller WHERE id IN (:ids) ORDER BY id",
                new MapSqlParameterSource("ids", sellerIds));
        if (sellers.size() != sellerIds.size()) {
            throw TrustProblem.badRequest("allowedSellerIds contains an unknown seller.");
        }

        List<String> orderedSlugs = categories.stream().map(c -> (String) c.get("slug")).toList();
        List<Long> orderedSellers = sellers.stream().map(s -> ((Number) s.get("id")).longValue()).toList();
        ConsentText.Terms consent = new ConsentText.Terms(agent.name(), weekly, perOrder, askAbove,
                categories.stream().map(c -> (String) c.get("name")).toList(),
                sellers.stream().map(s -> (String) s.get("name")).toList(),
                sellers.stream().filter(s -> !Boolean.TRUE.equals(s.get("verified")))
                        .map(s -> (String) s.get("name")).toList(),
                r.newSellerRequiresApproval(), r.validityDays());
        return new Terms(agent.agentId(), weekly, perOrder, askAbove, orderedSlugs, orderedSellers,
                r.newSellerRequiresApproval(), r.validityDays(), consent);
    }

    private static long required(Long value, String field) {
        if (value == null) {
            throw new TrustProblem(HttpStatus.BAD_REQUEST, "Invalid request", "invalid_request", field + " is required.");
        }
        return value;
    }
}

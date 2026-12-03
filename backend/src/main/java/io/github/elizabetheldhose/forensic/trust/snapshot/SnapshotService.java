package io.github.elizabetheldhose.forensic.trust.snapshot;

import io.github.elizabetheldhose.forensic.cart.dto.BillDto;
import io.github.elizabetheldhose.forensic.cart.service.BillCalculator;
import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.agent.AgentRequestAuth;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.crypto.UtcMicros;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotLineDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotLineRequest;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.SnapshotRequest;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.CartLine;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.LineRow;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.SnapshotRow;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Freezes the agent owner's current cart at CURRENT catalog prices. The request is signed by the
 * agent over:
 *
 * <pre>
 * limely-snapshot-request-v1
 * nonce=&lt;nonce&gt;
 * timestamp=&lt;unix seconds&gt;
 * </pre>
 */
@Service
public class SnapshotService {
    private final SnapshotRepository snapshots;
    private final AgentRequestAuth auth;
    private final BillCalculator bill;
    private final Clock clock;

    public SnapshotService(SnapshotRepository snapshots, AgentRequestAuth auth, BillCalculator bill, Clock clock) {
        this.snapshots = snapshots;
        this.auth = auth;
        this.bill = bill;
        this.clock = clock;
    }

    public static String canonicalRequest(String nonce, long timestamp) {
        return "limely-snapshot-request-v1\nnonce=" + nonce + "\ntimestamp=" + timestamp;
    }

    /**
     * The v2 request: the v1 text with a version bump, then one {@code line=<slug>|<quantity>} per requested line,
     * sorted by slug. A v1 signature never verifies a body that carries lines (and the reverse), so the lines cannot
     * be added to, or stripped from, a signed request.
     */
    public static String canonicalRequest(String nonce, long timestamp, List<SnapshotLineRequest> lines) {
        StringBuilder out = new StringBuilder("limely-snapshot-request-v2\nnonce=").append(nonce)
                .append("\ntimestamp=").append(timestamp);
        lines.stream().sorted(java.util.Comparator.comparing(SnapshotLineRequest::slug))
                .forEach(line -> out.append("\nline=").append(line.slug()).append('|').append(line.quantity()));
        return out.toString();
    }

    private static void checkLines(List<SnapshotLineRequest> lines) {
        if (lines.isEmpty() || lines.size() > 100) {
            throw TrustProblem.badRequest("lines must hold between 1 and 100 entries.");
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (SnapshotLineRequest line : lines) {
            if (line == null || line.slug() == null || line.slug().isBlank() || line.slug().length() > 200
                    || line.slug().contains("|") || line.slug().contains("\n") || line.slug().contains("\r")) {
                throw TrustProblem.badRequest("Each line needs a product slug.");
            }
            if (line.quantity() == null || line.quantity() < 1 || line.quantity() > 10_000) {
                throw TrustProblem.badRequest("Each line needs a quantity of at least 1.");
            }
            if (!seen.add(line.slug())) {
                throw TrustProblem.badRequest("Each product may appear once in lines.");
            }
        }
    }

    /** The cart narrowed to the requested quantities; a line that is not in the cart, or is short, is refused. */
    private static List<CartLine> narrowed(List<CartLine> cart, List<SnapshotLineRequest> lines) {
        java.util.Map<String, CartLine> bySlug = new java.util.HashMap<>();
        cart.forEach(line -> bySlug.put(line.slug(), line));
        List<CartLine> out = new java.util.ArrayList<>();
        for (CartLine line : cart) {
            for (SnapshotLineRequest wanted : lines) {
                if (wanted.slug().equals(line.slug())) {
                    out.add(new CartLine(line.productId(), line.slug(), line.name(), line.sellerId(),
                            line.categorySlug(), Math.min(wanted.quantity(), line.quantity()), line.pricePaise(),
                            line.mrpPaise(), line.active(), line.stockQty()));
                }
            }
        }
        for (SnapshotLineRequest wanted : lines) {
            CartLine inCart = bySlug.get(wanted.slug());
            if (inCart == null || inCart.quantity() < wanted.quantity()) {
                throw new TrustProblem(HttpStatus.UNPROCESSABLE_ENTITY, "Lines not in the cart",
                        "snapshot_lines_not_in_cart",
                        "'" + wanted.slug() + "' is not in the cart in the requested quantity.");
            }
        }
        return out;
    }

    @Transactional
    public SnapshotDto create(String agentIdHeader, String signature, SnapshotRequest request) {
        if (request == null || request.nonce() == null || !AgentRequestAuth.NONCE.matcher(request.nonce()).matches()) {
            throw TrustProblem.badRequest("nonce must be 16 to 64 characters of A-Z, a-z, 0-9, '_' or '-'.");
        }
        if (request.timestamp() == null || request.timestamp() < 0 || request.timestamp() > 99_999_999_999L) {
            throw TrustProblem.badRequest("timestamp must be Unix time in seconds.");
        }
        if (request.lines() != null) {
            checkLines(request.lines());
        }
        String canonical = request.lines() == null ? canonicalRequest(request.nonce(), request.timestamp())
                : canonicalRequest(request.nonce(), request.timestamp(), request.lines());
        Agent agent = auth.verify(agentIdHeader, canonical, signature)
                .orElseThrow(() -> TrustProblem.unauthorizedAgent("SIGNATURE",
                        "The agent signature is not valid."));
        Instant now = UtcMicros.truncate(clock.instant());
        if (!AgentRequestAuth.fresh(request.timestamp(), now)) {
            throw TrustProblem.unauthorizedAgent("STALE_TIMESTAMP",
                    "The request timestamp is more than 2 minutes from server time.");
        }
        if (!auth.consumeNonce(agent.agentId(), request.nonce(), now)) {
            throw TrustProblem.unauthorizedAgent("NONCE_REUSED", "This nonce was already used.");
        }

        List<CartLine> cart = snapshots.userCartLines(agent.userId());   // reassigned below when lines narrow it
        if (cart.isEmpty()) {
            throw new TrustProblem(HttpStatus.UNPROCESSABLE_ENTITY, "Cart is empty", "cart_empty",
                    "The cart is empty, so there is nothing to snapshot.");
        }
        if (request.lines() != null) {
            // Only the requested lines are frozen, priced and checked: the rest of the cart is not part of this payment.
            cart = narrowed(cart, request.lines());
        }
        return freeze(agent.userId(), agent.agentId(), cart, now);
    }

    /**
     * Freezes the user's WHOLE current cart for a payment the user makes themselves (no agent). The cart must not be
     * empty and every line must be active and in stock; the snapshot is the same immutable, hashed record an agent
     * payment uses, with a null agent.
     */
    @Transactional
    public SnapshotDto freezeWholeCart(long userId) {
        List<CartLine> cart = snapshots.userCartLines(userId);
        if (cart.isEmpty()) {
            throw new TrustProblem(HttpStatus.UNPROCESSABLE_ENTITY, "Cart is empty", "cart_empty",
                    "Your cart is empty, so there is nothing to pay for.");
        }
        return freeze(userId, null, cart, UtcMicros.truncate(clock.instant()));
    }

    /** Checks availability, prices the lines at current prices and stores the immutable snapshot. */
    private SnapshotDto freeze(long userId, UUID agentId, List<CartLine> cart, Instant now) {
        for (CartLine line : cart) {
            if (!line.active() || line.stockQty() < line.quantity()) {
                throw new TrustProblem(HttpStatus.UNPROCESSABLE_ENTITY, "Product unavailable", "product_unavailable",
                        "'" + line.slug() + "' is unavailable in the requested quantity. Update the cart first.");
            }
            if (line.slug().contains("|") || line.categorySlug().contains("|")) {
                throw new IllegalStateException("Catalog slug contains the canonical separator");
            }
        }
        BillDto priced = bill.calculate(cart.stream()
                .map(line -> new BillCalculator.PricedQuantity(line.pricePaise(), line.mrpPaise(), line.quantity()))
                .toList());
        List<LineRow> lines = cart.stream().map(line -> new LineRow(line.productId(), line.slug(), line.name(),
                line.sellerId(), line.categorySlug(), line.quantity(), line.pricePaise())).toList();

        SnapshotRow unhashed = new SnapshotRow(UUID.randomUUID(), userId, agentId, "INR",
                priced.itemTotalPaise(), priced.deliveryFeePaise(), priced.handlingFeePaise(), priced.toPayPaise(),
                null, now);
        SnapshotRow row = new SnapshotRow(unhashed.id(), unhashed.userId(), unhashed.agentId(), unhashed.currency(),
                unhashed.itemTotalPaise(), unhashed.deliveryFeePaise(), unhashed.handlingFeePaise(),
                unhashed.totalPaise(), SnapshotCanonical.hash(unhashed, lines), now);
        snapshots.insert(row, lines);
        return toDto(row, lines);
    }

    public static SnapshotDto toDto(SnapshotRow row, List<LineRow> lines) {
        return new SnapshotDto(row.id(), Hashing.hex(row.snapshotHash()), row.currency(),
                lines.stream().map(SnapshotService::toDto).toList(), row.itemTotalPaise(), row.deliveryFeePaise(),
                row.handlingFeePaise(), row.totalPaise(), row.createdAt());
    }

    public static SnapshotLineDto toDto(LineRow line) {
        return new SnapshotLineDto(line.productId(), line.productSlug(), line.productName(), line.sellerId(),
                line.categorySlug(), line.quantity(), line.unitPricePaise(),
                (long) line.unitPricePaise() * line.quantity());
    }
}

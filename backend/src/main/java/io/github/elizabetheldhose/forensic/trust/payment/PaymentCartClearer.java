package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.cart.repository.CartRepository;
import io.github.elizabetheldhose.forensic.cart.repository.CartRepository.CartRef;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentRepository.PaymentRow;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository;
import io.github.elizabetheldhose.forensic.trust.snapshot.SnapshotRepository.LineRow;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Takes the lines a SUCCEEDED payment paid for out of the user's cart, in the transaction that marks the payment
 * SUCCEEDED. Each cart line is reduced by the quantity in the payment's snapshot, never below zero, and a line that
 * reaches zero is deleted. Anything added after the snapshot was taken stays. Nothing is ever checked against order
 * history: buying the same product again later is normal.
 *
 * <p>Lock order: attempt+outbox (held by the caller) -> cart row -> cart lines; the ledger head, which the caller
 * takes next, stays last.</p>
 */
@Component
class PaymentCartClearer {
    private final NamedParameterJdbcTemplate jdbc;
    private final SnapshotRepository snapshots;
    private final CartRepository carts;

    PaymentCartClearer(NamedParameterJdbcTemplate jdbc, SnapshotRepository snapshots, CartRepository carts) {
        this.jdbc = jdbc;
        this.snapshots = snapshots;
        this.carts = carts;
    }

    /** @return the ledger payload of PAYMENT_CART_CLEARED: what the payment paid for and what left the cart */
    @Transactional(propagation = Propagation.MANDATORY)
    Map<String, Object> clear(PaymentRow row, Instant now) {
        UUID snapshotId = jdbc.queryForObject("SELECT snapshot_id FROM payment_attempt WHERE id = :id",
                new MapSqlParameterSource("id", row.attemptId()), UUID.class);
        List<LineRow> paid = snapshotId == null ? List.of() : snapshots.lines(snapshotId);
        Optional<CartRef> cart = carts.lockByUser(row.userId());
        Map<Long, Integer> inCart = cart.map(c -> carts.lockLineQuantities(c.id())).orElse(Map.of());

        List<Map<String, Object>> lines = new ArrayList<>();
        boolean changed = false;
        for (LineRow line : paid) {
            int before = inCart.getOrDefault(line.productId(), 0);
            int removed = Math.min(before, line.quantity());
            int after = before - removed;
            if (removed > 0) {
                long cartId = cart.orElseThrow().id();
                if (after == 0) {
                    carts.deleteLine(cartId, line.productId());
                } else {
                    carts.setQuantity(cartId, line.productId(), after);
                }
                changed = true;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("productId", line.productId());
            entry.put("slug", line.productSlug());
            entry.put("paidQty", line.quantity());
            entry.put("cartQtyBefore", before);
            entry.put("removedQty", removed);
            entry.put("cartQtyAfter", after);
            lines.add(entry);
        }
        if (changed) {
            // A client holding the old cart version must not be able to write over the cleared cart.
            carts.bumpVersion(cart.orElseThrow().id(), now);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("attemptId", row.attemptId().toString());
        payload.put("payer", row.payer());
        payload.put("snapshotId", snapshotId == null ? null : snapshotId.toString());
        payload.put("lines", lines);
        return payload;
    }
}

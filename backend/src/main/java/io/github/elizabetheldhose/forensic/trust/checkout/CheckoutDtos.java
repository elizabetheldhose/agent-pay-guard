package io.github.elizabetheldhose.forensic.trust.checkout;

import io.github.elizabetheldhose.forensic.cart.dto.CartDto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response bodies of the human checkout and the Orders API. Money is integer paise. */
public final class CheckoutDtos {
    private CheckoutDtos() {
    }

    /** The cart the user is about to pay for; {@code expectedTotalPaise} is what they saw. */
    public record CheckoutRequest(Long expectedTotalPaise) {}

    /** What blocks paying right now: an unresolved payment (either payer) or a running assistant task. */
    public record Blocker(String code, String message, String payer, UUID paymentId, String executionState) {}

    /** The whole-cart preview. {@code blocker} is null when Pay may be offered. */
    public record CheckoutPreview(CartDto cart, Blocker blocker) {}

    /** A payment of the signed-in user, as the checkout page polls it. */
    public record CheckoutPayment(UUID paymentId, String payer, long amountPaise, String executionState,
                                  Instant createdAt) {}

    public record OrderSummary(UUID id, String payer, String payerLabel, long totalPaise, int itemCount,
                               Instant paidAt) {}

    /** One page of orders; {@code nextBefore} is the cursor for "Load more", null on the last page. */
    public record OrderPage(List<OrderSummary> orders, String nextBefore) {}

    public record OrderLine(String slug, String name, int quantity, long unitPricePaise, long lineTotalPaise) {}

    public record OrderLedgerEntry(long seq, String type, Instant createdAt, String hash) {}

    public record OrderDetail(UUID id, String payer, String payerLabel, String status, Instant placedAt,
                              Instant paidAt, List<OrderLine> lines, long itemTotalPaise, long deliveryFeePaise,
                              long handlingFeePaise, long totalPaise, List<OrderLedgerEntry> ledger) {}
}

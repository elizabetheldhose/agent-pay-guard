package io.github.elizabetheldhose.forensic.cart.service;

import io.github.elizabetheldhose.forensic.cart.config.CartProperties;
import io.github.elizabetheldhose.forensic.cart.repository.CartRepository;
import io.github.elizabetheldhose.forensic.cart.repository.CartRepository.CartRef;
import io.github.elizabetheldhose.forensic.cart.repository.CartRepository.MergeLine;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Moves a guest cart onto a user at sign-in.
 *
 * <ul>
 *   <li>No user cart: the guest cart is reassigned to the user unchanged.</li>
 *   <li>Both exist: union of products. A product in both takes the larger quantity and keeps the
 *       user cart's {@code price_at_add}; every merged line is capped at {@code min(stock, cap)}.
 *       A line for an inactive or out-of-stock product is kept (capped at {@code cap} only, so it
 *       stays valid) and, as everywhere else, shown as unavailable and left out of the bill.
 *       The user cart's version is bumped and the guest cart deleted.</li>
 * </ul>
 *
 * <p>Must run inside the caller's transaction, which already holds the guest session lock. The
 * user cart row is locked before the guest cart row (see {@link CartRepository}). The quantities
 * are computed in Java, which is safe because every cart write takes the cart row lock first.</p>
 */
@Service
public class CartMergeService {
    private final CartRepository carts;
    private final CartProperties properties;
    private final Clock clock;

    public CartMergeService(CartRepository carts, CartProperties properties, Clock clock) {
        this.carts = carts;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * @param merged      lines from the guest cart were combined into an existing user cart
     * @param linesAdded  guest products that were not in the user cart
     * @param linesCapped merged lines whose quantity was lowered to the stock or per-line cap
     */
    public record MergeResult(boolean merged, int linesAdded, int linesCapped) {
        static final MergeResult NONE = new MergeResult(false, 0, 0);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public MergeResult mergeGuestCart(long guestSessionId, long userId) {
        // Fixed lock order: user cart row, then guest cart row.
        Optional<CartRef> userCart = carts.lockByUser(userId);
        Optional<CartRef> guestCart = carts.lockBySession(guestSessionId);
        if (guestCart.isEmpty()) {
            return MergeResult.NONE;
        }
        if (userCart.isEmpty()) {
            carts.reassignToUser(guestCart.get().id(), userId, clock.instant());
            return MergeResult.NONE;
        }

        long userCartId = userCart.get().id();
        long guestCartId = guestCart.get().id();
        List<MergeLine> guestLines = carts.findMergeLines(guestCartId);
        if (guestLines.isEmpty()) {
            carts.deleteCart(guestCartId);
            return MergeResult.NONE;
        }
        Map<Long, MergeLine> userLines = carts.findMergeLines(userCartId).stream()
                .collect(Collectors.toMap(MergeLine::productId, Function.identity()));

        int added = 0;
        int capped = 0;
        for (MergeLine guest : guestLines) {
            int limit = limitFor(guest);
            MergeLine existing = userLines.get(guest.productId());
            if (existing == null) {
                int quantity = Math.min(guest.quantity(), limit);
                carts.insertLine(userCartId, guest.productId(), quantity, guest.priceAtAddPaise(), guest.addedAt());
                added++;
                if (quantity < guest.quantity()) {
                    capped++;
                }
            } else {
                int wanted = Math.max(existing.quantity(), guest.quantity());
                int quantity = Math.min(wanted, limit);
                if (quantity != existing.quantity()) {
                    carts.setQuantity(userCartId, guest.productId(), quantity);
                }
                if (quantity < wanted) {
                    capped++;
                }
            }
        }
        carts.bumpVersion(userCartId, clock.instant());
        carts.deleteCart(guestCartId);
        return new MergeResult(true, added, capped);
    }

    private int limitFor(MergeLine line) {
        int cap = properties.maxQuantityPerLine();
        boolean available = line.active() && line.stockQty() > 0;
        return available ? Math.min(line.stockQty(), cap) : cap;
    }
}

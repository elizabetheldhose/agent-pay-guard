package io.github.elizabetheldhose.forensic.cart.service;

import io.github.elizabetheldhose.forensic.cart.config.CartProperties;
import io.github.elizabetheldhose.forensic.cart.dto.CartDto;
import io.github.elizabetheldhose.forensic.cart.dto.CartLineDto;
import io.github.elizabetheldhose.forensic.cart.exception.CartItemNotFoundException;
import io.github.elizabetheldhose.forensic.cart.exception.CartVersionConflictException;
import io.github.elizabetheldhose.forensic.cart.exception.InvalidCartRequestException;
import io.github.elizabetheldhose.forensic.cart.exception.OutOfStockException;
import io.github.elizabetheldhose.forensic.cart.repository.CartRepository;
import io.github.elizabetheldhose.forensic.cart.repository.CartRepository.CartRef;
import io.github.elizabetheldhose.forensic.cart.repository.CartRepository.LineRow;
import io.github.elizabetheldhose.forensic.cart.repository.CartRepository.ProductRow;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService.Lookup;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService.NewSession;
import io.github.elizabetheldhose.forensic.catalog.exception.ProductNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * Guest cart rules. Every write runs in one transaction and locks rows in the order
 * session → cart → cart_item (see {@link CartRepository}).
 */
@Service
public class CartService {
    private final CartRepository carts;
    private final ShopperSessionService sessions;
    private final BillCalculator billCalculator;
    private final CartProperties properties;
    private final Clock clock;

    public CartService(CartRepository carts, ShopperSessionService sessions, BillCalculator billCalculator,
                       CartProperties properties, Clock clock) {
        this.carts = carts;
        this.sessions = sessions;
        this.billCalculator = billCalculator;
        this.properties = properties;
        this.clock = clock;
    }

    /** Result of a write; {@code newSession} is non-null when this write created the session. */
    public record WriteResult(CartDto cart, NewSession newSession) {}

    @Transactional(readOnly = true)
    public CartDto getCart(Lookup shopper) {
        return findCart(shopper)
                .map(cart -> load(cart.id(), cart.version()))
                .orElseGet(() -> CartDto.empty(billCalculator.empty()));
    }

    /** The signed-in user's cart, or the guest session's cart. */
    private Optional<CartRef> findCart(Lookup shopper) {
        if (shopper.userId().isPresent()) {
            return carts.findByUser(shopper.userId().get());
        }
        return shopper.sessionId().flatMap(carts::findBySession);
    }

    /**
     * Adds {@code quantity} of a product, creating the session and cart on the first write.
     * Stock is checked before the upsert (422 at zero stock); the upsert itself also refuses
     * zero stock, so a concurrent stock change still ends in 422, never a constraint error.
     */
    @Transactional
    public WriteResult addItem(Lookup shopper, String slug, int quantity) {
        requireWithinCap(quantity);
        ProductRow product = carts.findProduct(slug).filter(ProductRow::active)
                .orElseThrow(() -> new ProductNotFoundException(slug));
        if (product.stockQty() <= 0) {
            throw outOfStock(slug);
        }

        NewSession created = null;
        long sid;
        if (shopper.sessionId().isPresent()) {
            sid = shopper.sessionId().get();
            sessions.touch(sid);
        } else {
            created = sessions.create();
            sid = created.id();
        }

        // Lock order: session (touch) → cart row (create-or-bump) → cart_item.
        CartRef cart = shopper.userId().isPresent()
                ? carts.lockForIncrementByUser(shopper.userId().get(), clock.instant())
                : carts.lockForIncrement(sid, clock.instant());
        carts.upsertIncrement(cart.id(), product.id(), quantity, properties.maxQuantityPerLine(), clock.instant())
                .orElseThrow(() -> outOfStock(slug));
        return new WriteResult(load(cart.id(), cart.version()), created);
    }

    /**
     * Sets a line's quantity under optimistic locking; 0 removes the line. Removing works even if
     * the product has since become inactive, so shoppers can always clear unavailable lines.
     */
    @Transactional
    public CartDto setQuantity(Lookup shopper, String slug, int quantity, long expectedVersion) {
        requireWithinCap(quantity);
        ProductRow product = carts.findProduct(slug).orElseThrow(() -> new ProductNotFoundException(slug));
        if (quantity > 0) {
            if (!product.active()) {
                throw new ProductNotFoundException(slug);
            }
            if (product.stockQty() <= 0) {
                throw outOfStock(slug);
            }
            if (quantity > product.stockQty()) {
                throw new OutOfStockException("Only " + product.stockQty() + " of '" + slug + "' in stock.");
            }
        }

        long sid = shopper.sessionId().orElseThrow(() -> new CartItemNotFoundException(slug));
        CartRef cart = findCart(shopper).orElseThrow(() -> new CartItemNotFoundException(slug));
        sessions.touch(sid);

        // Lock order: cart row first (conditional version bump), then cart_item.
        if (!carts.bumpVersionIfMatches(cart.id(), expectedVersion, clock.instant())) {
            throw new CartVersionConflictException(expectedVersion, carts.currentVersion(cart.id()));
        }
        boolean changed = quantity == 0
                ? carts.deleteLine(cart.id(), product.id())
                : carts.setQuantity(cart.id(), product.id(), quantity);
        if (!changed) {
            // Rolls back the version bump too.
            throw new CartItemNotFoundException(slug);
        }
        return load(cart.id(), expectedVersion + 1);
    }

    @Transactional
    public CartDto removeItem(Lookup shopper, String slug, long expectedVersion) {
        return setQuantity(shopper, slug, 0, expectedVersion);
    }

    // ---- Server-side callers acting for a signed-in user (the Limely Assistant's tool layer) ----
    // No browser session is involved; the same repository statements and lock order are used.

    @Transactional(readOnly = true)
    public CartDto getCartForUser(long userId) {
        return carts.findByUser(userId).map(cart -> load(cart.id(), cart.version()))
                .orElseGet(() -> CartDto.empty(billCalculator.empty()));
    }

    /** Adds {@code quantity} to the user's cart (creating it on first use). */
    @Transactional
    public CartDto addItemForUser(long userId, String slug, int quantity) {
        requireWithinCap(quantity);
        ProductRow product = carts.findProduct(slug).filter(ProductRow::active)
                .orElseThrow(() -> new ProductNotFoundException(slug));
        if (product.stockQty() <= 0) {
            throw outOfStock(slug);
        }
        CartRef cart = carts.lockForIncrementByUser(userId, clock.instant());
        carts.upsertIncrement(cart.id(), product.id(), quantity, properties.maxQuantityPerLine(), clock.instant())
                .orElseThrow(() -> outOfStock(slug));
        return load(cart.id(), cart.version());
    }

    /** Sets a line to exactly {@code quantity} (0 removes it), creating the line if needed. */
    @Transactional
    public CartDto setQuantityForUser(long userId, String slug, int quantity) {
        requireWithinCap(quantity);
        ProductRow product = carts.findProduct(slug).orElseThrow(() -> new ProductNotFoundException(slug));
        if (quantity > 0) {
            if (!product.active()) {
                throw new ProductNotFoundException(slug);
            }
            if (quantity > product.stockQty()) {
                throw new OutOfStockException(product.stockQty() <= 0 ? "'" + slug + "' is out of stock."
                        : "Only " + product.stockQty() + " of '" + slug + "' in stock.");
            }
        }
        CartRef cart = carts.lockForIncrementByUser(userId, clock.instant());
        boolean exists = carts.findLines(cart.id()).stream().anyMatch(line -> line.slug().equals(slug));
        if (quantity == 0) {
            if (!exists || !carts.deleteLine(cart.id(), product.id())) {
                throw new CartItemNotFoundException(slug);
            }
        } else if (exists) {
            carts.setQuantity(cart.id(), product.id(), quantity);
        } else {
            carts.upsertIncrement(cart.id(), product.id(), quantity, properties.maxQuantityPerLine(), clock.instant())
                    .orElseThrow(() -> outOfStock(slug));
        }
        return load(cart.id(), cart.version());
    }

    private CartDto load(long cartId, long version) {
        int cap = properties.maxQuantityPerLine();
        List<LineRow> rows = carts.findLines(cartId);
        List<CartLineDto> lines = rows.stream().map(row -> toLine(row, cap)).toList();
        List<BillCalculator.PricedQuantity> billable = lines.stream()
                .filter(CartLineDto::available)
                .map(line -> new BillCalculator.PricedQuantity(line.unitPricePaise(), line.mrpPaise(),
                        line.quantity()))
                .toList();
        int itemCount = billable.stream().mapToInt(BillCalculator.PricedQuantity::quantity).sum();
        return new CartDto(lines, billCalculator.calculate(billable), itemCount, version);
    }

    private static CartLineDto toLine(LineRow row, int cap) {
        boolean available = row.active() && row.stockQty() > 0;
        return new CartLineDto(row.slug(), row.name(), row.unitLabel(), row.imageUrl(), row.quantity(),
                row.pricePaise(), row.priceAtAddPaise(), row.pricePaise() != row.priceAtAddPaise(),
                (long) row.pricePaise() * row.quantity(), row.mrpPaise(),
                available ? Math.min(row.stockQty(), cap) : 0, available);
    }

    private void requireWithinCap(int quantity) {
        if (quantity > properties.maxQuantityPerLine()) {
            throw new InvalidCartRequestException(
                    "quantity must be at most " + properties.maxQuantityPerLine() + ".");
        }
    }

    private static OutOfStockException outOfStock(String slug) {
        return new OutOfStockException("'" + slug + "' is out of stock.");
    }
}

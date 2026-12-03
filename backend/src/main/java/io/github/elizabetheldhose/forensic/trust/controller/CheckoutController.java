package io.github.elizabetheldhose.forensic.trust.controller;

import io.github.elizabetheldhose.forensic.auth.service.NotSignedInException;
import io.github.elizabetheldhose.forensic.cart.dto.CartDto;
import io.github.elizabetheldhose.forensic.cart.service.CartService;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;
import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.CheckoutPayment;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.CheckoutPreview;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.CheckoutRequest;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.OrderDetail;
import io.github.elizabetheldhose.forensic.trust.checkout.CheckoutDtos.OrderPage;
import io.github.elizabetheldhose.forensic.trust.checkout.HumanCheckoutService;
import io.github.elizabetheldhose.forensic.trust.checkout.OrderQueryService;
import io.github.elizabetheldhose.forensic.trust.checkout.OrderQueryService.Filter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The signed-in shopper pays for their own cart and reads their paid orders (session cookie + Origin check; guests
 * get 401). This sits beside the InstantTrust user endpoints and shares their problem+json handler.
 */
@RestController
@RequestMapping("/api")
public class CheckoutController {
    private final ShopperSessionService sessions;
    private final CartService carts;
    private final HumanCheckoutService checkout;
    private final OrderQueryService orders;

    public CheckoutController(ShopperSessionService sessions, CartService carts, HumanCheckoutService checkout,
                              OrderQueryService orders) {
        this.sessions = sessions;
        this.carts = carts;
        this.checkout = checkout;
        this.orders = orders;
    }

    /** The cart the user would pay for, and what (if anything) blocks paying right now. */
    @GetMapping("/checkout")
    public ResponseEntity<CheckoutPreview> preview(HttpServletRequest request) {
        var lookup = sessions.lookup(request);
        long userId = lookup.userId().orElseThrow(NotSignedInException::new);
        CartDto cart = carts.getCart(lookup);
        return ok(new CheckoutPreview(cart, checkout.blocker(userId)));
    }

    /** Pays for the whole cart. One Idempotency-Key per checkout attempt; the same key never pays twice. */
    @PostMapping("/checkout")
    public ResponseEntity<CheckoutPayment> pay(@RequestHeader(value = "Idempotency-Key", required = false) String key,
                                               @RequestBody(required = false) CheckoutRequest body,
                                               HttpServletRequest request) {
        long userId = userId(request);
        if (body == null) {
            throw TrustProblem.badRequest("Request body is required.");
        }
        CheckoutPayment payment = checkout.checkout(userId, key, body.expectedTotalPaise());
        return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore()).body(payment);
    }

    /** One of the user's own payments, for the checkout page to poll until it is settled. */
    @GetMapping("/checkout/payments/{id}")
    public ResponseEntity<CheckoutPayment> payment(@PathVariable UUID id, HttpServletRequest request) {
        return ok(checkout.payment(userId(request), id).orElseThrow(() -> TrustProblem.notFound("Payment")));
    }

    @GetMapping("/orders")
    public ResponseEntity<OrderPage> list(@RequestParam(defaultValue = "all") String payer,
                                          @RequestParam(required = false) String before,
                                          @RequestParam(required = false) Integer limit,
                                          HttpServletRequest request) {
        return ok(orders.list(userId(request), Filter.parse(payer), before, limit));
    }

    @GetMapping("/orders/{id}")
    public ResponseEntity<OrderDetail> detail(@PathVariable UUID id, HttpServletRequest request) {
        return ok(orders.detail(userId(request), id));
    }

    private long userId(HttpServletRequest request) {
        return sessions.lookup(request).userId().orElseThrow(NotSignedInException::new);
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}

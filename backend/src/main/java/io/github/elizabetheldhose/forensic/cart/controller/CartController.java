package io.github.elizabetheldhose.forensic.cart.controller;

import io.github.elizabetheldhose.forensic.cart.dto.AddItemRequest;
import io.github.elizabetheldhose.forensic.cart.dto.CartDto;
import io.github.elizabetheldhose.forensic.cart.dto.SetQuantityRequest;
import io.github.elizabetheldhose.forensic.cart.service.CartService;
import io.github.elizabetheldhose.forensic.cart.service.CartService.WriteResult;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService;
import io.github.elizabetheldhose.forensic.cart.session.ShopperSessionService.Lookup;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Cart API. The shopper is identified only by the {@code limely_sid} cookie: a signed-in
 * session works on the user's cart (shared by all their devices), a guest session on its own
 * cart. GET never creates a session, and the first successful guest write does.
 *
 * <p>Bodies must be {@code application/json} (enforced by {@code @RequestBody}, which also keeps
 * plain cross-site form posts out). The mappings deliberately omit {@code consumes}: a
 * {@code consumes} mismatch is rejected before a handler is chosen, which bypasses
 * {@link CartExceptionHandler} and would surface as a 500 from the global handler.</p>
 */
@RestController
@RequestMapping("/api/cart")
@Validated
public class CartController {
    private static final String SLUG_TOO_LONG = "productSlug must be at most 120 characters.";

    private final CartService cartService;
    private final ShopperSessionService sessions;

    public CartController(CartService cartService, ShopperSessionService sessions) {
        this.cartService = cartService;
        this.sessions = sessions;
    }

    @GetMapping
    public ResponseEntity<CartDto> getCart(HttpServletRequest request) {
        Lookup lookup = sessions.lookup(request);
        ResponseCookie clear = lookup.staleCookie() ? sessions.clearingCookie() : null;
        return respond(cartService.getCart(lookup), clear);
    }

    @PostMapping("/items")
    public ResponseEntity<CartDto> addItem(@Valid @RequestBody AddItemRequest body, HttpServletRequest request) {
        Lookup lookup = sessions.lookup(request);
        WriteResult result = cartService.addItem(lookup, body.productSlug(), body.quantityOrDefault());
        ResponseCookie cookie = result.newSession() != null
                ? sessions.sessionCookie(result.newSession().token())
                : null;
        return respond(result.cart(), cookie);
    }

    @PatchMapping("/items/{productSlug}")
    public ResponseEntity<CartDto> setQuantity(
            @PathVariable @Size(max = 120, message = SLUG_TOO_LONG) String productSlug,
            @Valid @RequestBody SetQuantityRequest body,
            HttpServletRequest request) {
        Lookup lookup = sessions.lookup(request);
        return respond(cartService.setQuantity(lookup, productSlug, body.quantity(),
                body.expectedVersion()), null);
    }

    @DeleteMapping("/items/{productSlug}")
    public ResponseEntity<CartDto> removeItem(
            @PathVariable @Size(max = 120, message = SLUG_TOO_LONG) String productSlug,
            @RequestParam @Min(value = 0, message = "expectedVersion must be zero or greater.") long expectedVersion,
            HttpServletRequest request) {
        Lookup lookup = sessions.lookup(request);
        return respond(cartService.removeItem(lookup, productSlug, expectedVersion), null);
    }

    private static ResponseEntity<CartDto> respond(CartDto cart, ResponseCookie cookie) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (cookie != null) {
            builder.header(HttpHeaders.SET_COOKIE, cookie.toString());
        }
        return builder.body(cart);
    }
}

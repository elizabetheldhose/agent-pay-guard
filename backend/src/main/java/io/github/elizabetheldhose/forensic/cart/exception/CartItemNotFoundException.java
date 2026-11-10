package io.github.elizabetheldhose.forensic.cart.exception;

public class CartItemNotFoundException extends RuntimeException {
    public CartItemNotFoundException(String slug) {
        super("Product '" + slug + "' is not in the cart.");
    }
}

package io.github.elizabetheldhose.forensic.cart.dto;

import java.util.List;

/**
 * The shopper's cart. {@code itemCount} is the total quantity of available lines, and
 * {@code version} is the value to send back as {@code expectedVersion}.
 */
public record CartDto(List<CartLineDto> lines, BillDto bill, int itemCount, long version) {
    public static CartDto empty(BillDto emptyBill) {
        return new CartDto(List.of(), emptyBill, 0, 0);
    }
}

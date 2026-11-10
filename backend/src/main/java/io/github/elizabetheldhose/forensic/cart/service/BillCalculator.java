package io.github.elizabetheldhose.forensic.cart.service;

import io.github.elizabetheldhose.forensic.cart.config.CartProperties;
import io.github.elizabetheldhose.forensic.cart.dto.BillDto;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Computes the bill from CURRENT catalog prices. Pure integer-paise arithmetic, no I/O.
 *
 * <ul>
 *   <li>item total = sum(current price x quantity)</li>
 *   <li>MRP total = sum(max(MRP, price) x quantity); a missing MRP counts as the price</li>
 *   <li>delivery fee is waived when item total &gt;= the free-delivery threshold</li>
 *   <li>to pay = item total + delivery fee + handling fee</li>
 *   <li>savings = MRP total - item total (waived delivery is reported via {@code freeDelivery})</li>
 *   <li>an empty cart has an all-zero bill (no fees)</li>
 * </ul>
 */
@Component
public class BillCalculator {
    private final CartProperties properties;

    public BillCalculator(CartProperties properties) {
        this.properties = properties;
    }

    public record PricedQuantity(int unitPricePaise, Integer mrpPaise, int quantity) {}

    public BillDto calculate(List<PricedQuantity> items) {
        if (items.isEmpty()) {
            return empty();
        }
        long itemTotal = 0;
        long mrpTotal = 0;
        for (PricedQuantity item : items) {
            int mrp = item.mrpPaise() == null ? item.unitPricePaise()
                    : Math.max(item.mrpPaise(), item.unitPricePaise());
            itemTotal += (long) item.unitPricePaise() * item.quantity();
            mrpTotal += (long) mrp * item.quantity();
        }
        boolean freeDelivery = itemTotal >= properties.freeDeliveryThresholdPaise();
        long deliveryFee = freeDelivery ? 0 : properties.deliveryFeePaise();
        long shortfall = freeDelivery ? 0 : properties.freeDeliveryThresholdPaise() - itemTotal;
        long handlingFee = properties.handlingFeePaise();
        return new BillDto(itemTotal, mrpTotal, deliveryFee, freeDelivery, shortfall, handlingFee,
                itemTotal + deliveryFee + handlingFee, mrpTotal - itemTotal);
    }

    public BillDto empty() {
        return new BillDto(0, 0, 0, false, properties.freeDeliveryThresholdPaise(), 0, 0, 0);
    }
}

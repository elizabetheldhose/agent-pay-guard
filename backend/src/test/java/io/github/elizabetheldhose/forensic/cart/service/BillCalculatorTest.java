package io.github.elizabetheldhose.forensic.cart.service;

import io.github.elizabetheldhose.forensic.cart.config.CartProperties;
import io.github.elizabetheldhose.forensic.cart.dto.BillDto;
import io.github.elizabetheldhose.forensic.cart.service.BillCalculator.PricedQuantity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BillCalculatorTest {
    private final BillCalculator calculator = new BillCalculator(new CartProperties(10, 3000, 19900, 900));

    @Test
    void emptyCartHasAnAllZeroBill() {
        BillDto bill = calculator.calculate(List.of());
        assertThat(bill.itemTotalPaise()).isZero();
        assertThat(bill.deliveryFeePaise()).isZero();
        assertThat(bill.handlingFeePaise()).isZero();
        assertThat(bill.toPayPaise()).isZero();
        assertThat(bill.savingsPaise()).isZero();
    }

    @Test
    void belowThresholdChargesDeliveryAndHandling() {
        BillDto bill = calculator.calculate(List.of(
                new PricedQuantity(3000, 4000, 2),   // 6000, MRP 8000
                new PricedQuantity(5000, null, 1))); // 5000, no MRP: counts as the price
        assertThat(bill.itemTotalPaise()).isEqualTo(11000);
        assertThat(bill.mrpTotalPaise()).isEqualTo(13000);
        assertThat(bill.deliveryFeePaise()).isEqualTo(3000);
        assertThat(bill.freeDelivery()).isFalse();
        assertThat(bill.freeDeliveryShortfallPaise()).isEqualTo(8900);
        assertThat(bill.handlingFeePaise()).isEqualTo(900);
        assertThat(bill.toPayPaise()).isEqualTo(11000 + 3000 + 900);
        assertThat(bill.savingsPaise()).isEqualTo(2000);
    }

    @Test
    void thresholdIsInclusive() {
        BillDto justBelow = calculator.calculate(List.of(new PricedQuantity(19899, null, 1)));
        assertThat(justBelow.deliveryFeePaise()).isEqualTo(3000);
        assertThat(justBelow.freeDeliveryShortfallPaise()).isEqualTo(1);

        BillDto atThreshold = calculator.calculate(List.of(new PricedQuantity(19900, null, 1)));
        assertThat(atThreshold.deliveryFeePaise()).isZero();
        assertThat(atThreshold.freeDelivery()).isTrue();
        assertThat(atThreshold.freeDeliveryShortfallPaise()).isZero();
        assertThat(atThreshold.toPayPaise()).isEqualTo(19900 + 900);
    }

    @Test
    void mrpBelowPriceNeverProducesNegativeSavings() {
        BillDto bill = calculator.calculate(List.of(new PricedQuantity(5000, 4500, 2)));
        assertThat(bill.mrpTotalPaise()).isEqualTo(10000);
        assertThat(bill.savingsPaise()).isZero();
    }

    @Test
    void largeTotalsDoNotOverflowInt() {
        BillDto bill = calculator.calculate(List.of(new PricedQuantity(Integer.MAX_VALUE, null, 10)));
        assertThat(bill.itemTotalPaise()).isEqualTo(Integer.MAX_VALUE * 10L);
    }
}

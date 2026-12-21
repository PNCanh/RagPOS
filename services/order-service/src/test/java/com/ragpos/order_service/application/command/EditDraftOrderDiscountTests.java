package com.ragpos.order_service.application.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

class EditDraftOrderDiscountTests {

    @Test
    void allocatesExactlyByLargestRemainder() {
        assertEquals(amounts("33.34", "33.33", "33.33"),
                EditDraftOrder.allocate(new BigDecimal("100.00"), amounts("1.00", "1.00", "1.00")));
        assertEquals(amounts("2000.00", "1000.00"),
                EditDraftOrder.allocate(new BigDecimal("3000.00"), amounts("20000.00", "10000.00")));
        assertEquals(amounts("0.01", "0.00", "0.01"),
                EditDraftOrder.allocate(new BigDecimal("0.02"), amounts("1.00", "0.50", "1.00")));
        assertEquals(amounts("0.00", "0.00"),
                EditDraftOrder.allocate(new BigDecimal("0.00"), amounts("0.00", "0.00")));
    }

    @Test
    void neverAllocatesMoreThanALineIsWorth() {
        List<BigDecimal> nets = amounts("0.01", "0.02", "99.97", "0.00");
        List<BigDecimal> shares = EditDraftOrder.allocate(new BigDecimal("100.00"), nets);
        assertEquals(nets, shares);
        shares = EditDraftOrder.allocate(new BigDecimal("33.33"), amounts("10.00", "10.00", "10.00", "70.00"));
        assertEquals(new BigDecimal("33.33"), shares.stream().reduce(BigDecimal.ZERO, BigDecimal::add));
        for (BigDecimal share : shares) {
            assertEquals(2, share.scale());
        }
    }

    @Test
    void allocatesWholeDongForVndWhenEverythingIsWhole() {
        assertEquals(amounts("3334.00", "3333.00", "3333.00"),
                EditDraftOrder.allocate(new BigDecimal("10000.00"), amounts("20000.00", "20000.00", "20000.00"), "VND"));
        List<BigDecimal> nets = amounts("1.00", "2.00", "9997.00");
        assertEquals(nets, EditDraftOrder.allocate(new BigDecimal("10000.00"), nets, "VND"));
        assertEquals(amounts("1666.67", "3333.33"),
                EditDraftOrder.allocate(new BigDecimal("5000.00"), amounts("6172.50", "12345.00"), "VND"));
        assertEquals(amounts("33.34", "33.33", "33.33"),
                EditDraftOrder.allocate(new BigDecimal("100.00"), amounts("1.00", "1.00", "1.00"), "USD"));
    }

    @Test
    void aFullPercentDiscountNeverExceedsAFractionalVndNet() {
        BigDecimal net = new BigDecimal("6172.50");
        assertEquals(net, EditDraftOrder.orderDiscountAmount("PERCENT", new BigDecimal("100"), net, "VND"));
        assertEquals(new BigDecimal("617.00"),
                EditDraftOrder.orderDiscountAmount("PERCENT", new BigDecimal("10"), new BigDecimal("6172.50"), "VND"));
    }

    @Test
    void computesAmountOrPercentAndRejectsMoreThanTheNet() {
        BigDecimal net = new BigDecimal("33333.00");
        assertEquals(new BigDecimal("3333.00"),
                EditDraftOrder.orderDiscountAmount("PERCENT", new BigDecimal("10"), net, "VND"));
        assertEquals(new BigDecimal("3333.30"),
                EditDraftOrder.orderDiscountAmount("PERCENT", new BigDecimal("10"), net, "USD"));
        assertEquals(new BigDecimal("33333.00"),
                EditDraftOrder.orderDiscountAmount("PERCENT", new BigDecimal("100"), net, "VND"));
        assertEquals(new BigDecimal("5000.00"),
                EditDraftOrder.orderDiscountAmount("AMOUNT", new BigDecimal("5000.00"), net, "VND"));
        assertEquals(new BigDecimal("0.00"), EditDraftOrder.orderDiscountAmount(null, null, net, "VND"));
        assertThrows(EditDraftOrder.Conflict.class,
                () -> EditDraftOrder.orderDiscountAmount("AMOUNT", new BigDecimal("33333.01"), net, "VND"));
    }

    private static List<BigDecimal> amounts(String... values) {
        return java.util.Arrays.stream(values).map(BigDecimal::new).toList();
    }
}

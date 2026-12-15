package com.ragpos.payment_service.adapter.in.web;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import com.ragpos.payment_service.application.command.CashPayment;
import org.junit.jupiter.api.Test;

class InternalPaymentControllerTests {

    @Test
    void rejectsMissingOrMalformedServiceTokenBeforeServingRequests() {
        var payment = mock(CashPayment.class);
        assertThrows(IllegalArgumentException.class, () -> new InternalPaymentController(payment, ""));
        assertThrows(IllegalArgumentException.class, () -> new InternalPaymentController(payment, "short"));
    }
}

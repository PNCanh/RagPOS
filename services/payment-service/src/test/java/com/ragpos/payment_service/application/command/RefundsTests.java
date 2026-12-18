package com.ragpos.payment_service.application.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import com.ragpos.payment_service.application.command.Refunds.Item;
import com.ragpos.payment_service.application.command.Refunds.Request;
import org.junit.jupiter.api.Test;

class RefundsTests {

    private final Refunds.Store store = mock(Refunds.Store.class);
    private final Refunds refunds = new Refunds(store);
    private final UUID tenant = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();

    private Request request(String amount, List<Item> items) {
        return new Request(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new BigDecimal(amount), "vnd",
                " damaged ", items);
    }

    private static Item item(String allocated) {
        return new Item(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("1"),
                new BigDecimal(allocated));
    }

    private String code(Runnable call) {
        return assertThrows(DomainException.class, call::run).getErrorCode();
    }

    @Test
    void rejectsMissingKeyActorAndBadAmounts() {
        assertEquals("IDEMPOTENCY_KEY_REQUIRED", code(() -> refunds.create(tenant, actor, request("10", List.of()), " ", "order")));
        assertEquals("IDEMPOTENCY_KEY_REQUIRED", code(() -> refunds.create(tenant, actor, request("10", List.of()), "k".repeat(129), "order")));
        assertEquals("ACTOR_REQUIRED", code(() -> refunds.create(tenant, null, request("10", List.of()), "k", "order")));
        assertEquals("INVALID_AMOUNT", code(() -> refunds.create(tenant, actor, request("0", List.of()), "k", "order")));
        assertEquals("INVALID_AMOUNT", code(() -> refunds.create(tenant, actor, request("10.005", List.of()), "k", "order")));
        verifyNoInteractions(store);
    }

    @Test
    void rejectsAllocationAboveAmountAndDuplicateLines() {
        assertEquals("INVALID_ALLOCATION", code(() -> refunds.create(tenant, actor,
                request("10", List.of(item("6"), item("5"))), "k", "order")));
        Item one = item("5");
        assertEquals("INVALID_ALLOCATION", code(() -> refunds.create(tenant, actor,
                request("10", List.of(one, one)), "k", "order")));
        verifyNoInteractions(store);
    }

    @Test
    void passesNormalizedCommandWithAllocationStatus() {
        when(store.create(any())).thenReturn(null);
        refunds.create(tenant, actor, request("10", List.of(item("4"), item("6"))), " k ", "order-service");
        refunds.create(tenant, actor, request("10", List.of(item("4"))), "k2", "order-service");
        refunds.create(tenant, actor, request("10", List.of()), "k3", "order-service");
        var captor = org.mockito.ArgumentCaptor.forClass(Refunds.Create.class);
        verify(store, times(3)).create(captor.capture());
        assertEquals(List.of("COMPLETE", "PARTIAL", "NONE"),
                captor.getAllValues().stream().map(Refunds.Create::allocationStatus).toList());
        assertEquals("k", captor.getAllValues().getFirst().idempotencyKey());
        assertEquals("VND", captor.getAllValues().getFirst().currency());
        assertEquals("damaged", captor.getAllValues().getFirst().reason());
        assertEquals(new BigDecimal("10.00"), captor.getAllValues().getFirst().amount());
    }

    @Test
    void feedDefaultsAndClampsPaging() {
        when(store.succeededSince(any(), anyInt(), anyInt())).thenReturn(new Refunds.Page(List.of(), 0, 0));
        refunds.succeededSince(null, null, null);
        refunds.succeededSince(Instant.parse("2026-01-01T00:00:00Z"), -3, 9999);
        verify(store).succeededSince(Instant.EPOCH, 0, 100);
        verify(store).succeededSince(Instant.parse("2026-01-01T00:00:00Z"), 0, 500);
    }
}

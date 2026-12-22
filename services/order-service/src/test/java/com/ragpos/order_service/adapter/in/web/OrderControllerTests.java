package com.ragpos.order_service.adapter.in.web;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.ragpos.order_service.adapter.out.client.AuthProfileClient;
import com.ragpos.order_service.application.command.CompleteCashOrder;
import com.ragpos.order_service.application.command.CreateDraftOrder;
import com.ragpos.order_service.application.command.ManageOrderLifecycle;
import com.ragpos.order_service.application.query.FindOrder;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

class OrderControllerTests {

    private final UUID tenant = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final AuthProfileClient auth = mock(AuthProfileClient.class);
    private final CreateDraftOrder create = mock(CreateDraftOrder.class);
    private final FindOrder find = mock(FindOrder.class);
    private final MockMvc mvc =
            MockMvcBuilders.standaloneSetup(new OrderController(auth, create, find)).build();

    @Test
    void createsOrderUsingVerifiedIdentityAndRequestKey() throws Exception {
        authenticate("sales.order.create");
        when(create.execute(tenant, user, "create-1"))
                .thenReturn(new CreateDraftOrder.Result(order, "POS-1", user, Instant.EPOCH));

        mvc.perform(post("/api/orders").header("Authorization", "Bearer sample")
                        .header("Idempotency-Key", "create-1")
                        .param("tenantId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/orders/" + order));
    }

    @Test
    void rejectsAnonymousRequestsAndMissingPermissionsBeforeAccessingOrders() throws Exception {
        when(auth.authenticate(null, null)).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        mvc.perform(get("/api/orders/{orderId}", order)).andExpect(status().isUnauthorized());
        authenticate("sales.order.read.own");
        mvc.perform(post("/api/orders").header("Authorization", "Bearer sample"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(create, find);
    }

    @Test
    void forwardsSessionCookieToAuthProfileClient() throws Exception {
        when(auth.authenticate(null, "ragpos_access_token=cookie-sample"))
                .thenReturn(new AuthProfileClient.Profile(user, tenant, Set.of("sales.order.create"), false, false));
        when(create.execute(tenant, user, "cookie-create"))
                .thenReturn(new CreateDraftOrder.Result(order, "POS-2", user, Instant.EPOCH));

        mvc.perform(post("/api/orders")
                        .header("Cookie", "ragpos_access_token=cookie-sample")
                        .header("Idempotency-Key", "cookie-create"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/orders/" + order));
    }

    @Test
    void mapsIdempotencyConflictAndInaccessibleOrder() throws Exception {
        authenticate("sales.order.create", "sales.order.read.own");
        when(create.execute(tenant, user, "reused")).thenThrow(new CreateDraftOrder.RequestConflict());
        when(find.execute(tenant, user, false, order)).thenReturn(Optional.empty());

        mvc.perform(post("/api/orders").header("Authorization", "Bearer sample").header("Idempotency-Key", "reused"))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/orders/{orderId}", order).header("Authorization", "Bearer sample"))
                .andExpect(status().isNotFound());
    }

    @Test
    void enforcesDifferentPermissionsForConfirmAndCancel() throws Exception {
        var lifecycle = mock(ManageOrderLifecycle.class);
        var lifecycleMvc = MockMvcBuilders.standaloneSetup(
                new OrderLifecycleController(auth, lifecycle, mock(CompleteCashOrder.class))).build();
        authenticate("sales.order.create");
        lifecycleMvc.perform(post("/api/orders/{orderId}/confirm", order)
                        .header("Authorization", "Bearer sample"))
                .andExpect(status().isNoContent());
        verify(lifecycle).confirm(tenant, user, order);
        UUID draft = UUID.randomUUID();
        when(lifecycle.revise(tenant, user, order)).thenReturn(draft);
        lifecycleMvc.perform(post("/api/orders/{orderId}/revise", order)
                        .header("Authorization", "Bearer sample"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(draft.toString()));
        lifecycleMvc.perform(post("/api/orders/{orderId}/cancel", order)
                        .header("Authorization", "Bearer sample").contentType("application/json")
                        .content("{\"reason\":\"Customer request\"}"))
                .andExpect(status().isForbidden());

        authenticate("sales.order.cancel");
        lifecycleMvc.perform(post("/api/orders/{orderId}/cancel", order)
                        .header("Authorization", "Bearer sample").contentType("application/json")
                        .content("{\"reason\":\"Customer request\"}"))
                .andExpect(status().isNoContent());
        verify(lifecycle).cancel(tenant, user, order, "Customer request");
    }

    private void authenticate(String... permissions) {
        when(auth.authenticate("Bearer sample", null))
                .thenReturn(new AuthProfileClient.Profile(user, tenant, Set.of(permissions), false, false));
    }

    @Test
    void handlesCashCheckoutAndAppliesReadPermissionToReceipt() throws Exception {
        var cash = mock(CompleteCashOrder.class);
        var lifecycleMvc = MockMvcBuilders.standaloneSetup(
                new OrderLifecycleController(auth, mock(ManageOrderLifecycle.class), cash)).build();
        authenticate("sales.order.read.own");
        lifecycleMvc.perform(post("/api/orders/{orderId}/payments/cash", order)
                        .header("Authorization", "Bearer sample").header("Idempotency-Key", "cash"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(cash);

        authenticate("sales.order.create");
        doThrow(new CompleteCashOrder.InvalidKey()).when(cash).execute(tenant, user, order, null, null);
        lifecycleMvc.perform(post("/api/orders/{orderId}/payments/cash", order)
                        .header("Authorization", "Bearer sample"))
                .andExpect(status().isBadRequest());
        lifecycleMvc.perform(post("/api/orders/{orderId}/payments/cash", order)
                        .header("Authorization", "Bearer sample").header("Idempotency-Key", "cash"))
                .andExpect(status().isNoContent());
        verify(cash).execute(tenant, user, order, "cash", null);
        mvc.perform(get("/api/orders/{orderId}/receipt", order).header("Authorization", "Bearer sample"))
                .andExpect(status().isForbidden());
    }
}

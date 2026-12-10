package com.ragpos.order_service.adapter.in.web;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.ragpos.order_service.adapter.out.client.AuthProfileClient;
import com.ragpos.order_service.application.command.CreateDraftOrder;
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
        when(auth.authenticate(null)).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        mvc.perform(get("/api/orders/{orderId}", order)).andExpect(status().isUnauthorized());
        authenticate("sales.order.read.own");
        mvc.perform(post("/api/orders").header("Authorization", "Bearer sample"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(create, find);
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

    private void authenticate(String... permissions) {
        when(auth.authenticate("Bearer sample"))
                .thenReturn(new AuthProfileClient.Profile(user, tenant, Set.of(permissions), false, false));
    }
}

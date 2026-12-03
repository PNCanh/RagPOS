package com.ragpos.order_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.order_service.adapter.in.web.dto.OrderRequests.AddItem;
import com.ragpos.order_service.adapter.in.web.dto.OrderRequests.ApplyDiscount;
import com.ragpos.order_service.adapter.in.web.dto.OrderRequests.Cancel;
import com.ragpos.order_service.adapter.in.web.dto.OrderRequests.Confirm;
import com.ragpos.order_service.adapter.in.web.dto.OrderRequests.SetCustomer;
import com.ragpos.order_service.adapter.in.web.dto.OrderRequests.StartPayment;
import com.ragpos.order_service.adapter.in.web.dto.OrderRequests.UpdateItem;
import com.ragpos.order_service.application.port.in.OrderCheckoutUseCase;
import com.ragpos.order_service.application.port.in.OrderDraftUseCase;
import com.ragpos.order_service.application.port.in.OrderHistoryUseCase;
import com.ragpos.order_service.application.port.in.OrderLifecycleUseCase;
import com.ragpos.order_service.application.query.CheckoutView;
import com.ragpos.order_service.application.query.OrderDetailView;
import com.ragpos.order_service.application.query.OrderSearchFilter;
import com.ragpos.order_service.application.query.OrderView;
import com.ragpos.order_service.application.query.PageResult;
import com.ragpos.order_service.domain.model.OrderStatus;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

/** FR-POS01..10: draft orders at the POS, confirm, checkout, history and cancel. */
@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final OrderDraftUseCase drafts;
    private final OrderLifecycleUseCase lifecycle;
    private final OrderCheckoutUseCase checkout;
    private final OrderHistoryUseCase historyUseCase;

    public OrderController(OrderDraftUseCase drafts, OrderLifecycleUseCase lifecycle, OrderCheckoutUseCase checkout,
                           OrderHistoryUseCase historyUseCase) {
        this.drafts = drafts;
        this.lifecycle = lifecycle;
        this.checkout = checkout;
        this.historyUseCase = historyUseCase;
    }

    @PostMapping
    @RequirePermission("sales.order.create")
    public ResponseEntity<OrderView> create(AuthenticatedPrincipal principal,
                                            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(HttpStatus.CREATED).body(drafts.createDraft(principal, idempotencyKey));
    }

    /** FR-POS09: open orders for the POS tabs and the history search share one listing. */
    @GetMapping
    @RequirePermission({"sales.order.read.own", "sales.order.read.all", "sales.order.create"})
    public PageResult<OrderView> list(AuthenticatedPrincipal principal,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                      @RequestParam(required = false) OrderStatus status,
                                      @RequestParam(required = false) UUID createdBy,
                                      @RequestParam(required = false) String q,
                                      @RequestParam(required = false) UUID productId,
                                      @RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "20") int size) {
        return historyUseCase.search(principal, new OrderSearchFilter(from, to, status, createdBy, q, productId, page, size));
    }

    @GetMapping("/{orderId}")
    @RequirePermission({"sales.order.read.own", "sales.order.read.all", "sales.order.create"})
    public OrderView get(AuthenticatedPrincipal principal, @PathVariable UUID orderId) {
        return drafts.getOrder(principal, orderId);
    }

    /** Order plus its audit trail and settling payment. */
    @GetMapping("/{orderId}/detail")
    @RequirePermission({"sales.order.read.own", "sales.order.read.all", "sales.order.create"})
    public OrderDetailView detail(AuthenticatedPrincipal principal, @PathVariable UUID orderId) {
        return historyUseCase.detail(principal, orderId);
    }

    /** FR-POS10: cancel before any money is collected; a pending QR is expired and the hold released. */
    @PostMapping("/{orderId}/cancel")
    @RequirePermission("sales.order.cancel")
    public OrderView cancel(AuthenticatedPrincipal principal, @PathVariable UUID orderId, @Valid @RequestBody Cancel body) {
        return historyUseCase.cancel(principal, orderId, body.reason());
    }

    @PostMapping("/{orderId}/items")
    @RequirePermission("sales.order.create")
    public OrderView addItem(AuthenticatedPrincipal principal, @PathVariable UUID orderId, @Valid @RequestBody AddItem body) {
        return drafts.addItem(principal, orderId, body.productId(), body.quantity());
    }

    @PutMapping("/{orderId}/items/{orderItemId}")
    @RequirePermission("sales.order.create")
    public OrderView updateItem(AuthenticatedPrincipal principal, @PathVariable UUID orderId, @PathVariable UUID orderItemId,
                                @Valid @RequestBody UpdateItem body) {
        return drafts.updateItemQuantity(principal, orderId, orderItemId, body.quantity());
    }

    @DeleteMapping("/{orderId}/items/{orderItemId}")
    @RequirePermission("sales.order.create")
    public OrderView removeItem(AuthenticatedPrincipal principal, @PathVariable UUID orderId, @PathVariable UUID orderItemId) {
        return drafts.removeItem(principal, orderId, orderItemId);
    }

    @PutMapping("/{orderId}/discount")
    @RequirePermission("sales.order.create")
    public OrderView discount(AuthenticatedPrincipal principal, @PathVariable UUID orderId, @Valid @RequestBody ApplyDiscount body) {
        return drafts.applyDiscount(principal, orderId, body.type(), body.value());
    }

    @PutMapping("/{orderId}/customer")
    @RequirePermission("sales.order.create")
    public OrderView customer(AuthenticatedPrincipal principal, @PathVariable UUID orderId, @RequestBody SetCustomer body) {
        return drafts.setCustomer(principal, orderId, body.customerId());
    }

    /** Holds stock and moves the order to AWAITING_PAYMENT; expectedTotal guards against a stale screen. */
    @PostMapping("/{orderId}/confirm")
    @RequirePermission("sales.order.create")
    public OrderView confirm(AuthenticatedPrincipal principal, @PathVariable UUID orderId,
                             @RequestBody(required = false) Confirm body) {
        return lifecycle.confirm(principal, orderId, body == null ? null : body.expectedTotal());
    }

    /** Back to DRAFT for editing while nothing has been collected; releases the stock hold. */
    @PostMapping("/{orderId}/reopen")
    @RequirePermission("sales.order.create")
    public OrderView reopen(AuthenticatedPrincipal principal, @PathVariable UUID orderId) {
        return lifecycle.reopen(principal, orderId);
    }

    /** Starts collecting: CASH settles and completes the order now, QR answers PENDING with the payload to show. */
    @PostMapping("/{orderId}/payments")
    @RequirePermission("sales.order.create")
    public ResponseEntity<CheckoutView> startPayment(AuthenticatedPrincipal principal, @PathVariable UUID orderId,
                                                     @Valid @RequestBody StartPayment body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(checkout.startPayment(principal, orderId, body.method(), body.cashReceived()));
    }

    /** Polled while a QR is pending; applies a settled payment and finishes the order when it can. */
    @GetMapping("/{orderId}/payment-status")
    @RequirePermission({"sales.order.create", "sales.order.read.own", "sales.order.read.all"})
    public CheckoutView paymentStatus(AuthenticatedPrincipal principal, @PathVariable UUID orderId) {
        return checkout.paymentStatus(principal, orderId);
    }
}

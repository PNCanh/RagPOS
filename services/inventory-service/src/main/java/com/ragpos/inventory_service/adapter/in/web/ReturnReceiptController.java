package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.inventory_service.application.command.ManageReturnReceipts;
import com.ragpos.inventory_service.application.command.ManageReturnReceipts.ReceiveRequest;
import com.ragpos.inventory_service.application.port.out.ReturnReceiptStore.ReceiptView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import com.ragpos.inventory_service.application.port.out.ReturnReceiptStore.*;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Warehouse receives goods of an approved return. User JWT via ragpos-common (permission inventory.return.receive);
 * errors use the ragpos-common ApiErrorResponse shape.
 */
@RestController
@RequestMapping("/api/inventory/return-receipts")
@RequirePermission("inventory.return.receive")
@Tag(name = "Return receipts", description = "Nhận hàng trả vào kho")
public class ReturnReceiptController {

	public static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

	private final ManageReturnReceipts receipts;

	public ReturnReceiptController(ManageReturnReceipts receipts) {
		this.receipts = receipts;
	}

	@PostMapping
	@Operation(summary = "Nhận hàng trả (RETURN_IN)", description = "Cần header Idempotency-Key. Phần còn bán được cộng vào tồn kho, phần hư hỏng chỉ ghi nhận.")
	public ResponseEntity<ReceiptView> create(
			AuthenticatedPrincipal principal,
			@RequestHeader(value = IDEMPOTENCY_HEADER, required = false) String idempotencyKey,
			@RequestBody ReceiveRequest body) {
		ReceiptView view = receipts.receive(principal.requireTenantId(), principal.userId(), idempotencyKey, body);
		return ResponseEntity.status(HttpStatus.CREATED).body(view);
	}

	@GetMapping("/page")
    public List<ReceiptView> page(AuthenticatedPrincipal principal, @RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="20") int size) {
        return receipts.page(principal.requireTenantId(),q,page,size);
    }

    @GetMapping("/incidents/{id}/link")
    public Link link(AuthenticatedPrincipal principal,@PathVariable UUID id) {
        return receipts.link(principal.requireTenantId(),id,principal.userId(),"OWNER".equals(principal.role()));
    }

    @GetMapping("/source/{id}")
    public Source source(AuthenticatedPrincipal principal, @PathVariable UUID id) {
        return receipts.source(principal.requireTenantId(), id);
    }

    @PostMapping("/{receiptId}/incidents")
    public Incident report(AuthenticatedPrincipal principal, @PathVariable UUID receiptId,
            @RequestHeader(IDEMPOTENCY_HEADER) String key, @RequestBody Report body) {
        return receipts.report(principal.requireTenantId(),principal.userId(),key,receiptId,body);
    }

    @GetMapping("/{receiptId}/incidents")
    public List<Incident> incidents(AuthenticatedPrincipal principal, @PathVariable UUID receiptId) {
        return receipts.incidents(principal.requireTenantId(),receiptId);
    }

    @GetMapping("/{receiptId}")
	@Operation(summary = "Xem phiếu nhận hàng trả")
	public ReceiptView get(AuthenticatedPrincipal principal, @PathVariable UUID receiptId) {
		return receipts.get(principal.requireTenantId(), receiptId);
	}

	@GetMapping
	@Operation(summary = "Danh sách phiếu nhận hàng trả (lọc theo returnId)")
	public List<ReceiptView> list(AuthenticatedPrincipal principal, @RequestParam(required = false) UUID returnId) {
		return receipts.list(principal.requireTenantId(), returnId);
	}
}

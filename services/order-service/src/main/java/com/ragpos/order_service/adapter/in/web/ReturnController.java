package com.ragpos.order_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.order_service.adapter.in.web.dto.ReturnRequests.ApproveReturn;
import com.ragpos.order_service.adapter.in.web.dto.ReturnRequests.CreateReturn;
import com.ragpos.order_service.adapter.in.web.dto.ReturnRequests.Line;
import com.ragpos.order_service.adapter.in.web.dto.ReturnRequests.RejectReturn;
import com.ragpos.order_service.application.port.in.ReturnUseCase;
import com.ragpos.order_service.application.port.in.ReturnUseCase.ReturnFilter;
import com.ragpos.order_service.application.port.in.ReturnUseCase.ReturnLine;
import com.ragpos.order_service.application.query.PageResult;
import com.ragpos.order_service.application.query.ReturnView;
import com.ragpos.order_service.domain.model.ReturnStatus;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** FR-POS11: file, approve or reject a return; the counter and the warehouse both follow it here. */
@RestController
@RequestMapping("/api/returns")
public class ReturnController {

    private final ReturnUseCase returns;

    public ReturnController(ReturnUseCase returns) {
        this.returns = returns;
    }

    @PostMapping
    @RequirePermission("sales.return.create")
    public ResponseEntity<ReturnView> create(AuthenticatedPrincipal principal, @Valid @RequestBody CreateReturn body) {
        ReturnView view = returns.create(principal, body.orderId(), body.reason(), toLines(body.items()));
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping
    @RequirePermission({"sales.return.create", "sales.return.approve", "inventory.return.receive"})
    public PageResult<ReturnView> list(AuthenticatedPrincipal principal,
                                       @RequestParam(required = false) UUID orderId,
                                       @RequestParam(required = false) ReturnStatus status,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "20") int size) {
        return returns.list(principal.requireTenantId(), new ReturnFilter(orderId, status, page, size));
    }

    @GetMapping("/{returnId}")
    @RequirePermission({"sales.return.create", "sales.return.approve", "inventory.return.receive"})
    public ReturnView get(AuthenticatedPrincipal principal, @PathVariable UUID returnId) {
        return returns.get(principal.requireTenantId(), returnId);
    }

    @PostMapping("/{returnId}/approve")
    @RequirePermission("sales.return.approve")
    public ReturnView approve(AuthenticatedPrincipal principal, @PathVariable UUID returnId, @RequestBody(required = false) @Valid ApproveReturn body) {
        return returns.approve(principal, returnId, body == null ? List.of() : toLines(body.items()), body == null ? null : body.note());
    }

    @PostMapping("/{returnId}/reject")
    @RequirePermission("sales.return.approve")
    public ReturnView reject(AuthenticatedPrincipal principal, @PathVariable UUID returnId, @Valid @RequestBody RejectReturn body) {
        return returns.reject(principal, returnId, body.reason());
    }

    private static List<ReturnLine> toLines(List<Line> lines) {
        return lines == null ? List.of() : lines.stream().map(l -> new ReturnLine(l.orderItemId(), l.quantity())).toList();
    }
}

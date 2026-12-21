package com.ragpos.authentication_service.adapter.in.web;

import com.ragpos.authentication_service.application.port.in.InvoiceHeaderUseCase;
import com.ragpos.authentication_service.application.port.in.InvoiceHeaderUseCase.InvoiceHeaderView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Store and issuer details for the printed invoice.
 */
@Tag(name = "Authentication")
@RestController
@RequestMapping("/api/auth")
public class InvoiceHeaderController {

    private final InvoiceHeaderUseCase invoiceHeaderUseCase;
    private final AuthCookieService authCookieService;

    public InvoiceHeaderController(InvoiceHeaderUseCase invoiceHeaderUseCase, AuthCookieService authCookieService) {
        this.invoiceHeaderUseCase = invoiceHeaderUseCase;
        this.authCookieService = authCookieService;
    }

    @Operation(summary = "Thông tin cửa hàng và họ tên nhân viên lập đơn, dùng cho hóa đơn in")
    @GetMapping("/invoice-header")
    public ResponseEntity<InvoiceHeaderView> invoiceHeader(
            @RequestParam(required = false) UUID issuedBy,
            HttpServletRequest request
    ) {
        String rawAccessToken = authCookieService.extractAccessToken(request).orElse(null);
        return ResponseEntity.ok(invoiceHeaderUseCase.getInvoiceHeader(rawAccessToken, issuedBy));
    }
}

package com.ragpos.rag_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.application.query.StoreDocumentViews.StoreDocumentView;
import com.ragpos.rag_service.application.service.StoreDocumentService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;

/**
 * Documents the owner uploads for the assistant: {@code category=LAW} for legal documents (luật, nghị định, thông tư...)
 * and {@code category=STORE} for store documents (events, promotions, rules, suppliers...). The file is the raw request
 * body and its name the {@code fileName} parameter, so the upload passes the gateway without multipart parsing.
 */
@RestController
@RequestMapping("/api/knowledge/documents")
@RequirePermission("knowledge.manage")
public class StoreDocumentController {

    private final StoreDocumentService documents;

    public StoreDocumentController(StoreDocumentService documents) {
        this.documents = documents;
    }

    @GetMapping
    public List<StoreDocumentView> list(AuthenticatedPrincipal principal) {
        return documents.list(principal.requireTenantId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public StoreDocumentView upload(AuthenticatedPrincipal principal, @RequestParam String fileName,
                                    @RequestParam String category, HttpServletRequest request)
            throws IOException {
        if (request.getContentLengthLong() > StoreDocumentService.MAX_BYTES) {
            throw DomainException.badRequest("FILE_TOO_LARGE", "Tệp tối đa 10 MB.");
        }
        byte[] bytes;
        try (InputStream body = request.getInputStream()) {
            // One byte over the limit is enough to know the file is too large without buffering the rest.
            bytes = body.readNBytes((int) StoreDocumentService.MAX_BYTES + 1);
        }
        return documents.upload(principal.requireTenantId(), principal.userId(), fileName, category, bytes);
    }

    @DeleteMapping("/{documentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(AuthenticatedPrincipal principal, @PathVariable UUID documentId) {
        documents.delete(principal.requireTenantId(), documentId);
    }
}

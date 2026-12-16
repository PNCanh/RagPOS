package com.ragpos.rag_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.rag_service.application.query.ChatViews.AskResult;
import com.ragpos.rag_service.application.query.ChatViews.ConversationDetail;
import com.ragpos.rag_service.application.query.ChatViews.ConversationView;
import com.ragpos.rag_service.application.service.LawAssistantService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** SRS 2.2.5.2 "Hỏi đáp về luật": a user's conversations with the assistant, scoped to their tenant. */
@RestController
@RequestMapping("/api/law/conversations")
@RequirePermission("law.access")
public class LawAssistantController {

    public record AskRequest(String content) {
    }

    private final LawAssistantService assistant;

    public LawAssistantController(LawAssistantService assistant) {
        this.assistant = assistant;
    }

    @GetMapping
    public List<ConversationView> list(AuthenticatedPrincipal principal) {
        return assistant.list(principal.requireTenantId(), principal.userId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConversationView create(AuthenticatedPrincipal principal) {
        return assistant.create(principal.requireTenantId(), principal.userId());
    }

    @GetMapping("/{conversationId}")
    public ConversationDetail detail(AuthenticatedPrincipal principal, @PathVariable UUID conversationId) {
        return assistant.detail(principal.requireTenantId(), principal.userId(), conversationId);
    }

    @PostMapping("/{conversationId}/messages")
    public AskResult ask(AuthenticatedPrincipal principal, @PathVariable UUID conversationId, @RequestBody AskRequest request) {
        return assistant.ask(principal.requireTenantId(), principal.userId(), conversationId, request.content());
    }
}

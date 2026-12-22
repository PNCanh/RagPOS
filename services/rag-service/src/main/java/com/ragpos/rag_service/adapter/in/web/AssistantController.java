package com.ragpos.rag_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.rag_service.application.port.out.BusinessDataPort.Caller;
import com.ragpos.rag_service.application.query.ChatViews.AskResult;
import com.ragpos.rag_service.application.query.ChatViews.ConversationDetail;
import com.ragpos.rag_service.application.query.ChatViews.ConversationView;
import com.ragpos.rag_service.application.service.AssistantService;
import com.ragpos.rag_service.application.service.AssistantService.Asker;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * SRS 2.2.5.2 "Hỏi đáp", extended: a user's conversations with the assistant, scoped to their tenant. The assistant
 * answers about the household's sales (read with the user's own credentials, so it sees what the user may see), the
 * documents the owner uploaded (users holding knowledge.manage) and business law.
 */
@RestController
@RequestMapping("/api/law/conversations")
@RequirePermission("law.access")
public class AssistantController {

    public record AskRequest(String content) {
    }

    static final String KNOWLEDGE_MANAGE = "knowledge.manage";

    private final AssistantService assistant;

    public AssistantController(AssistantService assistant) {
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
    public AskResult ask(AuthenticatedPrincipal principal, @PathVariable UUID conversationId, @RequestBody AskRequest request,
                         @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                         @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie) {
        Asker asker = new Asker(principal.requireTenantId(), principal.userId(), principal.hasPermission(KNOWLEDGE_MANAGE),
                new Caller(authorization, cookie));
        return assistant.ask(asker, conversationId, request.content());
    }
}

package com.example.agent.core;

import com.example.agent.context.ContextManager;
import com.example.agent.exception.AgentException;
import com.example.agent.model.AgentRequest;
import com.example.agent.model.AgentResponse;
import com.example.agent.retrieval.RetrievalService;
import com.google.adk.agents.BaseAgent;
import com.google.adk.agents.RunConfig;
import com.google.adk.runner.InMemoryRunner;
import com.google.adk.sessions.Session;
import com.google.genai.types.Content;
import com.google.genai.types.Part;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Default {@link AgentRunner} backed by Google ADK's {@link InMemoryRunner}.
 *
 * On each turn:
 *   1. Resolves or creates an ADK session via {@link AgentSessionManager}
 *   2. Enriches the user message with conversation history via {@link ContextManager}
 *   3. Runs the agent and collects the final response
 *   4. Records the completed turn back into {@link ContextManager}
 *
 * To use a different execution backend, implement {@link AgentRunner},
 * annotate with {@code @Component @Primary}, and this bean steps aside.
 */
@Component
public class BaseAgentRunner implements AgentRunner {

    private static final Logger log = LoggerFactory.getLogger(BaseAgentRunner.class);

    private final InMemoryRunner      runner;
    private final AgentSessionManager sessionManager;
    private final ContextManager      contextManager;
    private final RetrievalService    retrievalService;

    public BaseAgentRunner(
            BaseAgent            rootAgent,
            AgentSessionManager  sessionManager,
            ContextManager       contextManager,
            RetrievalService     retrievalService
    ) {
        this.runner           = new InMemoryRunner(rootAgent);
        this.sessionManager   = sessionManager;
        this.contextManager   = contextManager;
        this.retrievalService = retrievalService;
        log.info("BaseAgentRunner ready — agent={}", rootAgent.name());
    }

    @Override
    public AgentResponse run(AgentRequest request) {
        long start = System.currentTimeMillis();

        // 1. Resolve or create ADK session
        Session session = sessionManager.resolveSession(
                runner, request.userId(), request.sessionId()
        );
        String sessionId = session.id();
        log.info("Agent turn — userId={} sessionId={}", request.userId(), sessionId);

        // 2a. When an applicationId is provided, ground the message in that
        //     application's indexed documents (RAG). Otherwise it's a plain chat.
        String groundedMessage = retrievalService.buildGroundedMessage(
                request.applicationId(), request.message(), request.includeAllVersions()
        );

        // 2b. Enrich with conversation history
        String contextualMessage = contextManager.buildContextualMessage(
                sessionId, groundedMessage
        );

        try {
            // 3. Run agent
            Content userContent = Content.fromParts(Part.fromText(contextualMessage));
            StringBuilder responseText = new StringBuilder();

            runner.runAsync(
                    session.userId(),
                    sessionId,
                    userContent,
                    RunConfig.builder().build()
            ).blockingForEach(event -> {
                if (event.finalResponse()) {
                    responseText.append(event.stringifyContent());
                }
            });

            String finalResponse = responseText.toString();
            long   duration      = System.currentTimeMillis() - start;

            // 4. Record turn into context
            contextManager.recordTurn(sessionId, request.message(), finalResponse);

            log.info("Agent turn complete — sessionId={} duration={}ms turns={}",
                    sessionId, duration, contextManager.getHistory(sessionId).size());

            return AgentResponse.of(sessionId, finalResponse, duration);

        } catch (Exception e) {
            log.error("Agent turn failed — sessionId={}", sessionId, e);
            throw new AgentException(toUserFacingMessage(e), e);
        }
    }

    /**
     * Translates a raw exception from the LLM/ADK layer into a clear,
     * actionable message for the caller. The original cause is still logged
     * above and attached to the thrown {@link AgentException}, so no detail is
     * lost — we only control what the API consumer sees.
     */
    private String toUserFacingMessage(Exception e) {
        String raw = e.getMessage() == null ? "" : e.getMessage();
        String lower = raw.toLowerCase();

        // Missing / empty Gemini (or other provider) API key — a server
        // configuration problem, not something the end user can fix.
        if (lower.contains("api key") || lower.contains("api_key")
                || lower.contains("google_api_key") || lower.contains("gemini_api_key")) {
            return "The agent is not configured correctly: the model API key is missing. "
                    + "Set GOOGLE_API_KEY (or agent.provider.api-key) and restart the service.";
        }

        // Authentication/authorization rejected by the provider.
        if (lower.contains("permission denied") || lower.contains("unauthenticated")
                || lower.contains("401") || lower.contains("403")
                || lower.contains("invalid api key") || lower.contains("api key not valid")) {
            return "The model rejected the request due to invalid or unauthorized credentials. "
                    + "Verify the configured API key has access to the selected model.";
        }

        // Provider rate limit / quota exhausted.
        if (lower.contains("quota") || lower.contains("rate limit")
                || lower.contains("resource exhausted") || lower.contains("429")) {
            return "The model is temporarily unavailable due to rate limiting or quota limits. "
                    + "Please wait a moment and try again.";
        }

        // Network / provider connectivity issues.
        if (lower.contains("timeout") || lower.contains("timed out")
                || lower.contains("connection refused") || lower.contains("unavailable")
                || lower.contains("deadline")) {
            return "Could not reach the model provider. Please check connectivity and try again.";
        }

        // Fallback: keep it generic rather than leaking library internals.
        return "The agent could not process this request. Please try again, "
                + "and if the problem persists contact support.";
    }
}

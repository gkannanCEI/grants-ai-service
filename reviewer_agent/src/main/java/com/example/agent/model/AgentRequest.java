package com.example.agent.model;

import jakarta.validation.constraints.NotBlank;

/**
 * Generic agent request used by {@link com.example.agent.core.AgentRunner}.
 *
 * @param userId        Caller's user identifier (required)
 * @param sessionId     Optional — pass a prior sessionId to continue a multi-turn conversation
 * @param applicationId Optional — when present, the agent answers using documents indexed
 *                      under this application (retrieval is scoped to it)
 * @param message       The user's message or instruction (required)
 * @param includeAllVersions When true, older versions of a re-uploaded document are searched too;
 *                      by default only the latest version of each document is searched
 */
public record AgentRequest(

        @NotBlank(message = "userId must not be blank")
        String userId,

        String sessionId,

        String applicationId,

        @NotBlank(message = "message must not be blank")
        String message,
        boolean includeAllVersions
) {
    /** Latest-version-only retrieval (the default). */
    public AgentRequest(String userId, String sessionId, String applicationId, String message) {
        this(userId, sessionId, applicationId, message, false);
    }

    /** Convenience factory for stateless single-turn calls. */
    public static AgentRequest of(String userId, String message) {
        return new AgentRequest(userId, null, null, message);
    }
}

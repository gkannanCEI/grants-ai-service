package com.example.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.example.agent.config.AgentProperties;
import com.example.agent.config.LlmModelFactory;
import com.example.agent.tools.DocumentReaderTool;
import com.google.adk.agents.BaseAgent;
import com.google.adk.agents.LlmAgent;
import com.google.adk.models.Gemini;
import com.google.adk.tools.BaseTool;
import com.google.adk.tools.FunctionTool;

/**
 * Domain agent wiring — Document Review Agent.
 *
 * ── How to build a new agent on this base ──
 *   1. Swap or add tools: create a @Component in com.example.agent.tools that implements AgentTool
 *   2. Inject it here and add FunctionTool.create(yourTool, "methodName") below
 *   3. Update agent.* in application.properties (name, instruction, model, provider)
 *
 * Everything else (running, session management, REST, error handling, vector store,
 * embeddings, multi-model) is handled by the base layer automatically.
 */
@Configuration
public class ReviewAgent {

    private static final Logger log = LoggerFactory.getLogger(ReviewAgent.class);

    private final AgentProperties   props;
    private final LlmModelFactory    modelFactory;
    private final DocumentReaderTool documentReaderTool;

    public ReviewAgent(
            AgentProperties              props,
            LlmModelFactory              modelFactory,
            DocumentReaderTool           documentReaderTool
    ) {
        this.props              = props;
        this.modelFactory       = modelFactory;
        this.documentReaderTool = documentReaderTool;
    }

    /**
     * Builds and exposes the ADK BaseAgent as a Spring bean.
     * Consumed by {@link com.example.agent.core.BaseAgentRunner}.
     */
    @Bean
    public BaseAgent rootAgent() {
        String modelString = modelFactory.resolveModelString();
        String provider    = LlmModelFactory.resolveProvider(props);
        log.info("Building ReviewAgent — model={} provider={}", modelString, provider);

        BaseTool readDocumentTool      = FunctionTool.create(documentReaderTool, "readDocument");
        BaseTool readByApplicationTool = FunctionTool.create(documentReaderTool, "readDocumentByApplicationId");

        LlmAgent.Builder builder = LlmAgent.builder()
                .name(props.getName())
                .description(props.getDescription())
                .instruction(props.getInstruction())
                .tools(readDocumentTool, readByApplicationTool);

        // For Gemini, build the model explicitly with the API key passed in, so
        // we do NOT depend on the ADK GenAI client finding GOOGLE_API_KEY in the
        // OS environment. The key comes from agent.provider.api-key (which can in
        // turn be fed by an env var). For other providers, pass the model string
        // and let the existing provider setup handle credentials.
        if ("gemini".equals(provider)) {
            String apiKey = modelFactory.resolveApiKey();
            if (apiKey.isBlank()) {
                throw new IllegalStateException(
                        "Gemini API key is not configured. Set agent.provider.api-key in "
                        + "application.properties or the GOOGLE_API_KEY environment variable.");
            }
            Gemini gemini = Gemini.builder()
                    .modelName(modelString)
                    .apiKey(apiKey)
                    .build();
            builder.model(gemini);
        } else {
            builder.model(modelString);
        }

        return builder.build();
    }
}

package com.example.agent.llm;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.example.agent.model.AdvisorInsightRequest;
import com.example.agent.model.FundingRoundRequest;

/** Picks the funding-round provider from {@code ai.provider} (default ollama). */
@Service
public class AiService implements AiProvider {

    private static final Logger log = LoggerFactory.getLogger(AiService.class);

    private final GeminiService geminiService;
    private final OllamaService ollamaService;
    private final String provider;

    public AiService(GeminiService geminiService,
                     OllamaService ollamaService,
                     @Value("${ai.provider:ollama}") String provider) {
        this.geminiService = geminiService;
        this.ollamaService = ollamaService;
        this.provider = provider;
    }

    @Override
    public FundingRoundRequest generateFundingRound(String prompt) {
        return activeProvider().generateFundingRound(prompt);
    }

    @Override
    public List<String> generateAdvisorInsights(AdvisorInsightRequest request) {
        return activeProvider().generateAdvisorInsights(request);
    }

    private AiProvider activeProvider() {
        String p = provider == null ? "ollama" : provider.trim().toLowerCase();
        switch (p) {
            case "gemini":
                return geminiService;
            case "ollama":
                return ollamaService;
            default:
                log.warn("Unknown ai.provider '{}', falling back to ollama", p);
                return ollamaService;
        }
    }
}

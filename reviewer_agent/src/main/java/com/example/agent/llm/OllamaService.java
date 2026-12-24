package com.example.agent.llm;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import com.example.agent.model.AdvisorInsightRequest;
import com.example.agent.model.FundingRoundRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Generates a funding round with a local Ollama model (/api/generate). */
@Service
public class OllamaService implements AiProvider {

    private final RestTemplate restTemplate;
    private final ObjectMapper mapper;
    private final String baseUrl;
    private final String model;

    public OllamaService(@Qualifier("ollamaRestTemplate") RestTemplate restTemplate,
                         ObjectMapper mapper,
                         @Value("${ollama.base.url:http://localhost:11434}") String baseUrl,
                         @Value("${ollama.model:llama3}") String model) {
        this.restTemplate = restTemplate;
        this.mapper = mapper;
        this.baseUrl = baseUrl;
        this.model = model;
    }

    @Override
    public FundingRoundRequest generateFundingRound(String prompt) {
        FundingRoundSupport.requirePrompt(prompt);
        String text = generateText(FundingRoundSupport.INSTRUCTION + prompt);
        return FundingRoundSupport.parse(mapper, "Ollama", FundingRoundSupport.stripFences(text));
    }

    @Override
    public List<String> generateAdvisorInsights(AdvisorInsightRequest request) {
        String text = generateText(AdvisorInsightSupport.buildPrompt(request));
        return AdvisorInsightSupport.toInsights(text);
    }

    private String generateText(String promptText) {
        String url = baseUrl + "/api/generate";
        Map<String, Object> body = Map.of(
                "model", model,
                "prompt", promptText,
                "stream", false);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);

        String response = FundingRoundSupport.callWithRetry(
                "Ollama /api/generate call failed", null,
                () -> restTemplate.postForObject(url, entity, String.class));

        String text;
        try {
            JsonNode node = mapper.readTree(response).get("response");
            text = node == null ? null : node.asText();
        } catch (Exception e) {
            throw new RuntimeException("Failed to read Ollama response: " + e.getMessage());
        }
        if (text == null || text.isBlank()) {
            throw new RuntimeException("Ollama returned empty response text");
        }
        return text;
    }
}

package com.example.agent.llm;

import java.util.LinkedHashMap;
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
import com.fasterxml.jackson.databind.ObjectMapper;

/** Generates a funding round with Google Gemini (REST generateContent). */
@Service
public class GeminiService implements AiProvider {

    private final RestTemplate restTemplate;
    private final ObjectMapper mapper;
    private final String baseUrl;
    private final String model;
    private final String apiKey;

    public GeminiService(@Qualifier("geminiRestTemplate") RestTemplate restTemplate,
                         ObjectMapper mapper,
                         @Value("${gemini.base.url:}") String baseUrl,
                         @Value("${gemini.model:}") String model,
                         @Value("${gemini.api.key:}") String apiKey) {
        this.restTemplate = restTemplate;
        this.mapper = mapper;
        this.baseUrl = baseUrl;
        this.model = model;
        this.apiKey = apiKey;
    }

    @Override
    public FundingRoundRequest generateFundingRound(String prompt) {
        FundingRoundSupport.requirePrompt(prompt);
        String text = generateText(FundingRoundSupport.INSTRUCTION + prompt, true);
        return FundingRoundSupport.parse(mapper, "Gemini", FundingRoundSupport.stripFences(text));
    }

    @Override
    public List<String> generateAdvisorInsights(AdvisorInsightRequest request) {
        String text = generateText(AdvisorInsightSupport.buildPrompt(request), false);
        return AdvisorInsightSupport.toInsights(text);
    }

    private String generateText(String promptText, boolean jsonOutput) {
        String url = baseUrl + model + ":generateContent?key=" + apiKey;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("contents", List.of(Map.of(
                "role", "user",
                "parts", List.of(Map.of("text", promptText)))));
        if (jsonOutput) {
            body.put("generationConfig", Map.of("responseMimeType", "application/json"));
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);

        String response = FundingRoundSupport.callWithRetry(
                "Gemini API call failed", apiKey,
                () -> restTemplate.postForObject(url, entity, String.class));

        String text;
        try {
            text = mapper.readTree(response)
                    .get("candidates").get(0)
                    .get("content").get("parts").get(0)
                    .get("text").asText();
        } catch (Exception e) {
            throw new RuntimeException("Failed to extract text from Gemini response: "
                    + FundingRoundSupport.redact(e.getMessage(), apiKey));
        }
        if (text == null || text.isBlank()) {
            throw new RuntimeException("Gemini returned empty text content");
        }
        return text;
    }
}

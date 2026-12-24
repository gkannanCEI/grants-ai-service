package com.example.agent.web;

import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.agent.llm.AiService;
import com.example.agent.model.AdvisorInsightRequest;
import com.example.agent.model.FundingRoundRequest;

/** AI Assistant — turns a sentence into a pre-filled funding round. Saves nothing. */
@RestController
@RequestMapping("/api/ai")
public class AiController {

    private static final Logger log = LoggerFactory.getLogger(AiController.class);

    private final AiService aiService;

    public AiController(AiService aiService) {
        this.aiService = aiService;
    }

    @PostMapping("/generate-funding-round")
    public ResponseEntity<?> generateFundingRound(@RequestBody(required = false) AiPromptRequest request) {
        try {
            String prompt = request == null ? null : request.getPrompt();
            FundingRoundRequest result = aiService.generateFundingRound(prompt);
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            log.error("AI funding-round generation failed: {}", e.getMessage());
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "AI generation failed: " + e.getMessage()));
        }
    }

    @PostMapping("/advisor-insights")
    public ResponseEntity<?> advisorInsights(@RequestBody(required = false) AdvisorInsightRequest request) {
        if (request == null) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "AdvisorInsightRequest context must not be null"));
        }
        try {
            List<String> insights = aiService.generateAdvisorInsights(request);
            return ResponseEntity.ok(insights);
        } catch (Exception e) {
            log.error("AI advisor insights generation failed: {}", e.getMessage());
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "AI advisor insights generation failed: " + e.getMessage()));
        }
    }
}

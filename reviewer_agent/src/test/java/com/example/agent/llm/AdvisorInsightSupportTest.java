package com.example.agent.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

import com.example.agent.model.AdvisorInsightRequest;
import com.fasterxml.jackson.databind.ObjectMapper;

class AdvisorInsightSupportTest {

    private AdvisorInsightRequest request() {
        AdvisorInsightRequest r = new AdvisorInsightRequest();
        r.setRoundName("DPP Round 2026");
        r.setTotalFundsAvailable(new BigDecimal("28000000"));
        r.setRemainingFunds(new BigDecimal("7000000"));
        r.setHomeStartPct(new BigDecimal("60"));
        r.setHomeStartAllocated(new BigDecimal("16800000"));
        r.setNahiPct(new BigDecimal("40"));
        r.setNahiAllocated(new BigDecimal("11200000"));
        r.setDaysToExhaustion(45);
        r.setVelocityPercent(112.345);
        r.setVelocityTodayCount(12);
        r.setVelocitySevenDayAvg(9.87);
        r.setCloseDate("2026-12-31");
        r.setComplianceRisk("Low");
        return r;
    }

    @Test
    void prompt_containsFormattedContext() {
        String p = AdvisorInsightSupport.buildPrompt(request());
        assertTrue(p.startsWith("You are an AI financial advisor for a Grants Down-Payment Program (DPP) system."));
        assertTrue(p.contains("Funding Round: DPP Round 2026\n"));
        assertTrue(p.contains("Total Funds Available: $28000000\n"));
        assertTrue(p.contains("Remaining Funds Percentage: 25.0%\n"));
        assertTrue(p.contains("Reservation Velocity vs 7-day Average: 112.3%\n"));
        assertTrue(p.contains("7-day Average Daily Reservations: 9.9\n"));
        assertTrue(p.contains("Round Close Date: 2026-12-31\n"));
        assertTrue(p.contains("Compliance Risk Level: Low\n"));
        assertTrue(p.endsWith("Provide your advisory insights now (one plain sentence per line, no formatting):"));
    }

    @Test
    void prompt_omitsOptionalLinesAndPercentageWhenMissing() {
        AdvisorInsightRequest r = request();
        r.setRoundName(" ");
        r.setCloseDate(null);
        r.setComplianceRisk("");
        r.setTotalFundsAvailable(BigDecimal.ZERO);
        String p = AdvisorInsightSupport.buildPrompt(r);
        assertFalse(p.contains("Funding Round:"));
        assertFalse(p.contains("Round Close Date:"));
        assertFalse(p.contains("Compliance Risk Level:"));
        assertFalse(p.contains("Remaining Funds Percentage:"));
    }

    @Test
    void toInsights_stripsBulletsAndNumbersAndBlankLines() {
        List<String> out = AdvisorInsightSupport.toInsights(
                "- First one\n\n* Second one\r\n\u2022 Third one\n1. Fourth one\n2) Fifth one\n  Plain one  ");
        assertEquals(List.of("First one", "Second one", "Third one", "Fourth one", "Fifth one", "Plain one"), out);
    }

    @Test
    void toInsights_emptyThrows() {
        assertThrows(RuntimeException.class, () -> AdvisorInsightSupport.toInsights("  \n - \n"));
    }

    @Test
    void gemini_returnsCleanedInsights_withoutJsonMimeType() throws Exception {
        RestTemplate rest = mock(RestTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        String text = "- Watch the burn rate.\n- Rebalance HomeStart.";
        String envelope = mapper.writeValueAsString(java.util.Map.of("candidates", List.of(
                java.util.Map.of("content", java.util.Map.of("parts", List.of(java.util.Map.of("text", text)))))));
        when(rest.postForObject(any(String.class), any(), eq(String.class))).thenReturn(envelope);

        GeminiService service = new GeminiService(rest, mapper, "http://g/models/", "m", "K");
        assertEquals(List.of("Watch the burn rate.", "Rebalance HomeStart."),
                service.generateAdvisorInsights(request()));
    }

    @Test
    void ollama_returnsCleanedInsights() throws Exception {
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForObject(any(String.class), any(), eq(String.class)))
                .thenReturn("{\"response\":\"1. Slow down.\\n2. Reallocate funds.\"}");
        OllamaService service = new OllamaService(rest, new ObjectMapper(), "http://o", "llama3");
        assertEquals(List.of("Slow down.", "Reallocate funds."), service.generateAdvisorInsights(request()));
    }
}

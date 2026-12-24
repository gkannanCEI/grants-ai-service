package com.example.agent.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import com.example.agent.model.FundingRoundRequest;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

class GeminiServiceTest {

    private static final String KEY = "SECRET-KEY";
    private static final String JSON = "{\"roundName\":\"DPP Round 2026\",\"programType\":\"DPP\","
            + "\"closeDate\":\"2026-12-31\",\"totalFundsAvailable\":28000000,\"extra\":1,"
            + "\"programAllocations\":[{\"programName\":\"HomeStart\",\"allocationPercentage\":100}]}";

    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private RestTemplate rest;
    private GeminiService service;

    @BeforeEach
    void setUp() {
        rest = mock(RestTemplate.class);
        service = new GeminiService(rest, mapper, "http://gemini/models/", "m", KEY);
    }

    private void respondWith(Object... responses) {
        var stub = when(rest.postForObject(any(String.class), any(), eq(String.class)));
        for (Object r : responses) {
            if (r instanceof RuntimeException e) {
                stub = stub.thenThrow(e);
            } else {
                stub = stub.thenReturn((String) r);
            }
        }
    }

    private String envelope(String text) throws Exception {
        return mapper.writeValueAsString(Map.of("candidates", java.util.List.of(
                Map.of("content", Map.of("parts", java.util.List.of(Map.of("text", text)))))));
    }

    @Test
    void plainResponse_isParsed() throws Exception {
        respondWith(envelope(JSON));
        FundingRoundRequest r = service.generateFundingRound("Create DPP Round 2026");
        assertEquals("DPP Round 2026", r.getRoundName());
        assertEquals(LocalDate.of(2026, 12, 31), r.getCloseDate());
        assertEquals(0, new BigDecimal("28000000").compareTo(r.getTotalFundsAvailable()));
        assertEquals("HomeStart", r.getProgramAllocations().get(0).getProgramName());
        assertTrue(mapper.writeValueAsString(r).contains("\"closeDate\":\"2026-12-31\""));
    }

    @Test
    void fencedResponse_isParsed() throws Exception {
        respondWith(envelope("```json\n" + JSON + "\n```"));
        assertEquals("DPP Round 2026", service.generateFundingRound("x").getRoundName());
    }

    @Test
    void emptyCandidates_failsToExtract() throws Exception {
        respondWith("{\"candidates\":[]}");
        RuntimeException e = assertThrows(RuntimeException.class, () -> service.generateFundingRound("x"));
        assertTrue(e.getMessage().startsWith("Failed to extract text from Gemini response"));
    }

    @Test
    void blankText_isRejected() throws Exception {
        respondWith(envelope("   "));
        RuntimeException e = assertThrows(RuntimeException.class, () -> service.generateFundingRound("x"));
        assertEquals("Gemini returned empty text content", e.getMessage());
    }

    @Test
    void invalidJson_reportsRawText() throws Exception {
        respondWith(envelope("not json"));
        RuntimeException e = assertThrows(RuntimeException.class, () -> service.generateFundingRound("x"));
        assertTrue(e.getMessage().startsWith("Failed to parse Gemini JSON into FundingRoundRequest"));
        assertTrue(e.getMessage().endsWith("| Raw text: not json"));
    }

    @Test
    void retry_failFailThenSucceed() throws Exception {
        respondWith(new RestClientException("boom1"), new RestClientException("boom2"), envelope(JSON));
        assertEquals("DPP Round 2026", service.generateFundingRound("x").getRoundName());
        verify(rest, times(3)).postForObject(any(String.class), any(), eq(String.class));
    }

    @Test
    void allAttemptsFail_neverLeaksTheApiKey() {
        respondWith(new RestClientException("bad url ?key=" + KEY), new RestClientException("x"),
                new RestClientException("bad url ?key=" + KEY));
        RuntimeException e = assertThrows(RuntimeException.class, () -> service.generateFundingRound("x"));
        assertTrue(e.getMessage().startsWith("Gemini API call failed after 3 attempts: "));
        assertFalse(e.getMessage().contains(KEY));
    }

    @Test
    void blankPrompt_isIllegalArgument() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.generateFundingRound("  "));
        assertEquals("Prompt must not be empty", e.getMessage());
    }
}

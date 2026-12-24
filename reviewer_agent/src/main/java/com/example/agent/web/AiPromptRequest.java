package com.example.agent.web;

import lombok.Data;

/** Request body for {@code POST /api/ai/generate-funding-round}. */
@Data
public class AiPromptRequest {
    private String prompt;
}

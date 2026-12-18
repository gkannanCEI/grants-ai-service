package com.example.agent.llm;

import com.example.agent.model.FundingRoundRequest;

public interface AiProvider {
    FundingRoundRequest generateFundingRound(String prompt);
}

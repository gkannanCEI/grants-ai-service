package com.example.agent.llm;

import java.util.List;

import com.example.agent.model.AdvisorInsightRequest;
import com.example.agent.model.FundingRoundRequest;

public interface AiProvider {
    FundingRoundRequest generateFundingRound(String prompt);

    List<String> generateAdvisorInsights(AdvisorInsightRequest request);
}

package com.example.agent.model;

import java.math.BigDecimal;

import lombok.Data;

/** Funding-round financial metrics sent to the AI financial advisor. */
@Data
public class AdvisorInsightRequest {

    private BigDecimal totalFundsAvailable;
    private BigDecimal remainingFunds;
    private BigDecimal homeStartPct;
    private BigDecimal nahiPct;
    private BigDecimal homeStartAllocated;
    private BigDecimal nahiAllocated;
    private int daysToExhaustion;
    private double velocityPercent;
    private int velocityTodayCount;
    private double velocitySevenDayAvg;

    /** yyyy-MM-dd, nullable. */
    private String closeDate;
    /** Low / Medium / High, nullable. */
    private String complianceRisk;
    private String roundName;
}

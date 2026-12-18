package com.example.agent.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import lombok.Data;

/** Pre-filled funding-round object returned by the AI assistant. Nothing is persisted. */
@Data
public class FundingRoundRequest {

    private String roundName;
    private String programType;
    private String description;

    private Boolean useAcquisitionCosts;
    private Boolean useRehabilitation;
    private Boolean useOther;
    private String otherUseDescription;

    private LocalDate enrollmentOpenDate;
    private LocalDate reservationOpenDate;
    private String reservationCloseMethod;
    private LocalDate closeDate;
    private LocalDate boardApprovalDate;

    private BigDecimal totalFundsAvailable;

    private Boolean individualSubsidyMinEnabled;
    private BigDecimal individualSubsidyMin;
    private Boolean individualSubsidyMaxEnabled;
    private BigDecimal individualSubsidyMax;

    private Boolean limitFundsPerMember;
    private BigDecimal memberFundLimit;
    private BigDecimal defaultLimitPerMember;

    private List<ProgramAllocationRequest> programAllocations;
    private String allocationDrawdownEvent;

    private Integer reservationCompletionExpirationDays;
    private Integer reservationExpirationDays;
    private Integer disbursementSubmissionExpirationDays;

    private Integer reminderEmailCompletionDays;
    private Integer reminderEmailExpirationDays;
    private Integer reminderEmailReservationSubmissionDays;
    private Integer reminderEmailReservationExpirationDays;
    private Integer reminderEmailDisbursementSubmissionDays;
    private Integer reminderEmailPendingClarificationDays;

    private Boolean incomeGuidelineHudCounty;
    private Boolean incomeGuidelineHudState;
    private Boolean incomeGuidelineNativeAmerican;

    private String workbookFileName;
    private String workbookFileData;

    private Boolean secondReviewerRequired;
    private String secondReviewerUsername;
    private String glNumber;

    private Boolean processingCompleted;
    private BigDecimal remainingFunds;
    private String status;

    @Data
    public static class ProgramAllocationRequest {
        private String programName;
        private BigDecimal allocationPercentage;
    }
}

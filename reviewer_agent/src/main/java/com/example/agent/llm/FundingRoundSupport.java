package com.example.agent.llm;

import java.util.function.Supplier;

import com.example.agent.model.FundingRoundRequest;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Shared instruction, retry loop and JSON clean-up for the funding-round providers. */
final class FundingRoundSupport {

    static final int MAX_ATTEMPTS = 3;

    static final String INSTRUCTION = """
            You are a JSON generator for a Grants Down-Payment Program (DPP) system. Given a natural language description of a funding round, respond with ONLY a raw JSON object (no markdown code fences, no explanation, no extra text — just the JSON). The JSON must contain exactly these fields:
            {
              "roundName": string,
              "programType": "AHP" or "DPP" string (or "DPP" as default if not specified),
              "description": string,
              "useAcquisitionCosts": boolean,
              "useRehabilitation": boolean,
              "useOther": boolean,
              "otherUseDescription": string or null,
              "enrollmentOpenDate": "yyyy-MM-dd" string,
              "reservationOpenDate": "yyyy-MM-dd" string,
              "reservationCloseMethod": one of ["Close Date", "Exhaustion", "Manual"],
              "closeDate": "yyyy-MM-dd" string,
              "boardApprovalDate": "yyyy-MM-dd" string or null,
              "totalFundsAvailable": number,
              "individualSubsidyMinEnabled": boolean,
              "individualSubsidyMin": number or null,
              "individualSubsidyMaxEnabled": boolean,
              "individualSubsidyMax": number or null,
              "limitFundsPerMember": boolean,
              "memberFundLimit": number or null,
              "defaultLimitPerMember": number or null,
              "programAllocations": array of {"programName": string, "allocationPercentage": number},
              "allocationDrawdownEvent": one of ["Eligible Approval", "Final Approval", "Disbursement"],
              "reservationCompletionExpirationDays": integer,
              "reservationExpirationDays": integer,
              "disbursementSubmissionExpirationDays": integer,
              "reminderEmailReservationSubmissionDays": integer,
              "reminderEmailReservationExpirationDays": integer,
              "reminderEmailDisbursementSubmissionDays": integer,
              "reminderEmailPendingClarificationDays": integer,
              "reminderEmailCompletionDays": integer,
              "reminderEmailExpirationDays": integer,
              "incomeGuidelineHudCounty": boolean,
              "incomeGuidelineHudState": boolean,
              "incomeGuidelineNativeAmerican": boolean,
              "secondReviewerRequired": boolean,
              "secondReviewerUsername": string or null,
              "glNumber": string or null,
              "processingCompleted": boolean
            }
            Deduce the field values intelligently from the user prompt context. If certain fields are not mentioned, provide reasonable defaults. Do not include any fields other than those listed above. Do not wrap the JSON in markdown fences (no ```json). Return only the raw JSON object.

            User request:""" + " ";

    private FundingRoundSupport() {
    }

    static void requirePrompt(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("Prompt must not be empty");
        }
    }

    /** Runs the call up to 3 times, sleeping 1000 ms * attempt between failures. */
    static <T> T callWithRetry(String failureMessage, String secret, Supplier<T> call) {
        Exception last = null;
        T result = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                result = call.get();
                break;
            } catch (Exception e) {
                last = e;
                if (attempt < MAX_ATTEMPTS) {
                    try {
                        Thread.sleep(1000L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }
        if (result == null) {
            String msg = last == null ? "empty response body" : last.getMessage();
            throw new RuntimeException(failureMessage + " after " + MAX_ATTEMPTS + " attempts: "
                    + redact(msg, secret));
        }
        return result;
    }

    static String stripFences(String text) {
        String t = text.trim();
        if (t.startsWith("```")) {
            t = t.replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "").trim();
        }
        return t;
    }

    static FundingRoundRequest parse(ObjectMapper mapper, String providerName, String text) {
        try {
            return mapper.readValue(text, FundingRoundRequest.class);
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse " + providerName
                    + " JSON into FundingRoundRequest: " + e.getMessage() + " | Raw text: " + text);
        }
    }

    static String redact(String message, String secret) {
        if (message == null || secret == null || secret.isBlank()) {
            return message;
        }
        return message.replace(secret, "***");
    }
}

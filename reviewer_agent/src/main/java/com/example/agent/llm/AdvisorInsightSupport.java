package com.example.agent.llm;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.example.agent.model.AdvisorInsightRequest;

/** Builds the advisor prompt and turns the model's text into a clean list of sentences. */
final class AdvisorInsightSupport {

    private static final Pattern LIST_MARKER = Pattern.compile("^([\\-\\*•]|\\d+[\\.\\)])\\s*");

    private static final String HEADER = """
            You are an AI financial advisor for a Grants Down-Payment Program (DPP) system. Based on the following financial metrics, provide 5 to 7 concise advisory bullet points. Rules:
            - Return plain text only — no markdown, no asterisks, no hyphens, no numbering.
            - One advisory sentence per line.
            - Each sentence must be actionable and specific to the data provided.
            - Cover: fund exhaustion forecast, program allocation balance, reallocation suggestions, velocity trends, compliance flags, and remaining-funds thresholds.

            Financial context:
            """;

    private static final String FOOTER =
            "\nProvide your advisory insights now (one plain sentence per line, no formatting):";

    private AdvisorInsightSupport() {
    }

    static String buildPrompt(AdvisorInsightRequest r) {
        StringBuilder sb = new StringBuilder(HEADER);
        if (hasText(r.getRoundName())) {
            sb.append("Funding Round: ").append(r.getRoundName().trim()).append('\n');
        }
        sb.append("Total Funds Available: $").append(plain(r.getTotalFundsAvailable())).append('\n');
        sb.append("Remaining Funds: $").append(plain(r.getRemainingFunds())).append('\n');
        BigDecimal total = r.getTotalFundsAvailable();
        if (total != null && total.signum() > 0 && r.getRemainingFunds() != null) {
            BigDecimal pct = r.getRemainingFunds().multiply(BigDecimal.valueOf(100))
                    .divide(total, 1, RoundingMode.HALF_UP);
            sb.append("Remaining Funds Percentage: ").append(pct.toPlainString()).append("%\n");
        }
        sb.append("HomeStart Allocation Percentage: ").append(plain(r.getHomeStartPct())).append("%\n");
        sb.append("HomeStart Allocated Amount: $").append(plain(r.getHomeStartAllocated())).append('\n');
        sb.append("NAHI Allocation Percentage: ").append(plain(r.getNahiPct())).append("%\n");
        sb.append("NAHI Allocated Amount: $").append(plain(r.getNahiAllocated())).append('\n');
        sb.append("Estimated Days to Fund Exhaustion: ").append(r.getDaysToExhaustion()).append('\n');
        sb.append("Reservation Velocity vs 7-day Average: ")
                .append(String.format(Locale.US, "%.1f", r.getVelocityPercent())).append("%\n");
        sb.append("Today's Reservation Count: ").append(r.getVelocityTodayCount()).append('\n');
        sb.append("7-day Average Daily Reservations: ")
                .append(String.format(Locale.US, "%.1f", r.getVelocitySevenDayAvg())).append('\n');
        if (hasText(r.getCloseDate())) {
            sb.append("Round Close Date: ").append(r.getCloseDate().trim()).append('\n');
        }
        if (hasText(r.getComplianceRisk())) {
            sb.append("Compliance Risk Level: ").append(r.getComplianceRisk().trim()).append('\n');
        }
        return sb.append(FOOTER).toString();
    }

    static List<String> toInsights(String text) {
        List<String> lines = Arrays.stream(text.split("\n"))
                .map(String::trim)
                .map(l -> LIST_MARKER.matcher(l).replaceFirst(""))
                .map(String::trim)
                .filter(l -> !l.isEmpty())
                .toList();
        if (lines.isEmpty()) {
            throw new RuntimeException("AI returned no advisory insights");
        }
        return lines;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static String plain(BigDecimal v) {
        return v == null ? "0" : v.toPlainString();
    }
}

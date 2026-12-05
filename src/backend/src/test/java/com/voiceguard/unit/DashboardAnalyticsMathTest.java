package com.voiceguard.unit;

import com.voiceguard.analytics.DashboardAnalyticsService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DashboardAnalyticsMathTest {

    @Test
    void complianceRateIsNullWhenNoCompletedCallsExist() {
        assertThat(DashboardAnalyticsService.computeComplianceRate(0, 0)).isNull();
        assertThat(DashboardAnalyticsService.computeEvaluationCoverage(0, 0)).isEqualTo(0.0);
        assertThat(DashboardAnalyticsService.computeEvaluationCoverage(0, 10)).isEqualTo(0.0);
    }

    @Test
    void complianceRateAndEvaluationCoverageComputeExactCompletedOnlyRatios() {
        // Suppose 10 total calls: 2 COMPLETED (1 COMPLIANT, 1 NON_COMPLIANT), 5 PENDING, 2 NEEDS_HUMAN_REVIEW, 1 DEAD_LETTERED
        assertThat(DashboardAnalyticsService.computeComplianceRate(1, 2)).isEqualTo(0.5);
        assertThat(DashboardAnalyticsService.computeEvaluationCoverage(2, 10)).isEqualTo(0.2);

        // Rounding precision check
        assertThat(DashboardAnalyticsService.computeComplianceRate(1, 3)).isEqualTo(0.3333);
        assertThat(DashboardAnalyticsService.computeComplianceRate(2, 3)).isEqualTo(0.6667);
        assertThat(DashboardAnalyticsService.computeEvaluationCoverage(3, 3)).isEqualTo(1.0);
    }
}

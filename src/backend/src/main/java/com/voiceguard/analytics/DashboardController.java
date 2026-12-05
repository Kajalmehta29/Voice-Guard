package com.voiceguard.analytics;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/dashboard")
public class DashboardController {

    private final DashboardAnalyticsService analyticsService;

    public DashboardController(DashboardAnalyticsService analyticsService) {
        this.analyticsService = analyticsService;
    }

    @GetMapping("/summary")
    public DashboardAnalyticsService.DashboardSummaryDto getSummary() {
        return analyticsService.getSummary();
    }

    @GetMapping("/agents")
    public List<DashboardAnalyticsService.AgentMetricsDto> getAgentBreakdown() {
        return analyticsService.getAgentBreakdown();
    }

    @GetMapping("/policies")
    public List<DashboardAnalyticsService.PolicyMetricsDto> getPolicyBreakdown() {
        return analyticsService.getPolicyBreakdown();
    }

    @GetMapping("/trends")
    public List<DashboardAnalyticsService.TrendBucketDto> getTrends(
            @RequestParam(defaultValue = "14") int days
    ) {
        return analyticsService.getDailyTrends(days);
    }

    @GetMapping("/activity")
    public DashboardAnalyticsService.ActivityFeedDto getActivity(
            @RequestParam(defaultValue = "20") int limit
    ) {
        return analyticsService.getRecentActivity(limit);
    }
}

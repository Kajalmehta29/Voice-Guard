package com.voiceguard.analytics;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * Provides pure, non-misleading BFSI compliance analytics:
 * <ul>
 *   <li>{@code complianceRate} is strictly computed over {@code COMPLETED} evaluations only
 *       ({@code compliantCalls / completedCalls}, or {@code null} when {@code completedCalls == 0}).</li>
 *   <li>{@code evaluationCoverage} is reported separately ({@code completedCalls / totalCalls}).</li>
 *   <li>Pending, failed, review-required, and dead-lettered calls NEVER inflate complianceRate.</li>
 * </ul>
 */
@Service
public class DashboardAnalyticsService {

    private final JdbcTemplate jdbcTemplate;

    public DashboardAnalyticsService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public static Double computeComplianceRate(long compliantCalls, long completedCalls) {
        if (completedCalls <= 0) {
            return null;
        }
        return BigDecimal.valueOf((double) compliantCalls / completedCalls)
                .setScale(4, RoundingMode.HALF_UP)
                .doubleValue();
    }

    public static double computeEvaluationCoverage(long completedCalls, long totalCalls) {
        if (totalCalls <= 0) {
            return 0.0;
        }
        return BigDecimal.valueOf((double) completedCalls / totalCalls)
                .setScale(4, RoundingMode.HALF_UP)
                .doubleValue();
    }

    @Transactional(readOnly = true)
    public DashboardSummaryDto getSummary() {
        CallCounts counts = jdbcTemplate.queryForObject("""
                SELECT
                    COUNT(*) AS total_calls,
                    COUNT(*) FILTER (WHERE status = 'COMPLETED') AS completed_calls,
                    COUNT(*) FILTER (WHERE status IN ('INGESTED', 'QUEUED', 'PROCESSING', 'RETRY_SCHEDULED')) AS pending_calls,
                    COUNT(*) FILTER (WHERE status = 'NEEDS_HUMAN_REVIEW') AS needs_human_review_calls,
                    COUNT(*) FILTER (WHERE status = 'DEAD_LETTERED') AS dead_lettered_calls,
                    COUNT(*) FILTER (WHERE status = 'COMPLETED' AND compliance_outcome = 'COMPLIANT') AS compliant_calls,
                    COUNT(*) FILTER (WHERE compliance_outcome = 'NON_COMPLIANT') AS non_compliant_calls,
                    COUNT(*) FILTER (WHERE compliance_outcome = 'INDETERMINATE') AS indeterminate_calls
                FROM audit_calls
                """, (rs, rowNum) -> new CallCounts(
                rs.getLong("total_calls"),
                rs.getLong("completed_calls"),
                rs.getLong("pending_calls"),
                rs.getLong("needs_human_review_calls"),
                rs.getLong("dead_lettered_calls"),
                rs.getLong("compliant_calls"),
                rs.getLong("non_compliant_calls"),
                rs.getLong("indeterminate_calls")
        ));

        ViolationCounts vCounts = jdbcTemplate.queryForObject("""
                SELECT
                    COUNT(*) AS total_violations,
                    COUNT(*) FILTER (WHERE severity = 'CRITICAL') AS critical_violations,
                    COUNT(*) FILTER (WHERE severity = 'HIGH') AS high_violations,
                    COUNT(*) FILTER (WHERE review_status IN ('OPEN', 'IN_REVIEW', 'ESCALATED')) AS open_review_violations
                FROM violations
                """, (rs, rowNum) -> new ViolationCounts(
                rs.getLong("total_violations"),
                rs.getLong("critical_violations"),
                rs.getLong("high_violations"),
                rs.getLong("open_review_violations")
        ));

        CallCounts c = counts != null ? counts : new CallCounts(0, 0, 0, 0, 0, 0, 0, 0);
        ViolationCounts v = vCounts != null ? vCounts : new ViolationCounts(0, 0, 0, 0);

        return new DashboardSummaryDto(
                c.totalCalls(),
                c.completedCalls(),
                c.pendingCalls(),
                c.needsHumanReviewCalls(),
                c.deadLetteredCalls(),
                c.compliantCalls(),
                c.nonCompliantCalls(),
                c.indeterminateCalls(),
                computeComplianceRate(c.compliantCalls(), c.completedCalls()),
                computeEvaluationCoverage(c.completedCalls(), c.totalCalls()),
                v.totalViolations(),
                v.criticalViolations(),
                v.highViolations(),
                v.openReviewViolations()
        );
    }

    @Transactional(readOnly = true)
    public List<AgentMetricsDto> getAgentBreakdown() {
        return jdbcTemplate.query("""
                SELECT
                    a.id AS agent_id,
                    a.external_agent_id,
                    a.name AS agent_name,
                    a.domain,
                    a.model_version,
                    COUNT(DISTINCT c.id) AS total_calls,
                    COUNT(DISTINCT c.id) FILTER (WHERE c.status = 'COMPLETED') AS completed_calls,
                    COUNT(DISTINCT c.id) FILTER (WHERE c.status = 'COMPLETED' AND c.compliance_outcome = 'COMPLIANT') AS compliant_calls,
                    COUNT(DISTINCT c.id) FILTER (WHERE c.compliance_outcome = 'NON_COMPLIANT') AS non_compliant_calls,
                    COUNT(DISTINCT c.id) FILTER (WHERE c.status = 'NEEDS_HUMAN_REVIEW') AS needs_human_review_calls,
                    COUNT(v.id) AS violation_count,
                    COUNT(v.id) FILTER (WHERE v.severity = 'CRITICAL') AS critical_violation_count
                FROM agents a
                LEFT JOIN audit_calls c ON c.agent_id = a.id
                LEFT JOIN violations v ON v.call_id = c.id
                GROUP BY a.id, a.external_agent_id, a.name, a.domain, a.model_version
                ORDER BY critical_violation_count DESC, violation_count DESC, total_calls DESC
                """, (rs, rowNum) -> {
            long total = rs.getLong("total_calls");
            long completed = rs.getLong("completed_calls");
            long compliant = rs.getLong("compliant_calls");
            return new AgentMetricsDto(
                    rs.getObject("agent_id", UUID.class),
                    rs.getString("external_agent_id"),
                    rs.getString("agent_name"),
                    rs.getString("domain"),
                    rs.getString("model_version"),
                    total,
                    completed,
                    compliant,
                    rs.getLong("non_compliant_calls"),
                    rs.getLong("needs_human_review_calls"),
                    computeComplianceRate(compliant, completed),
                    computeEvaluationCoverage(completed, total),
                    rs.getLong("violation_count"),
                    rs.getLong("critical_violation_count")
            );
        });
    }

    @Transactional(readOnly = true)
    public List<PolicyMetricsDto> getPolicyBreakdown() {
        return jdbcTemplate.query("""
                SELECT
                    p.id AS policy_id,
                    p.code,
                    pv.name,
                    pv.category,
                    pv.severity,
                    p.active,
                    p.current_version,
                    COUNT(v.id) AS violation_count,
                    COUNT(v.id) FILTER (WHERE v.review_status IN ('OPEN', 'IN_REVIEW', 'ESCALATED')) AS open_violation_count,
                    COUNT(v.id) FILTER (WHERE v.review_status = 'CONFIRMED') AS confirmed_violation_count,
                    COUNT(v.id) FILTER (WHERE v.review_status = 'DISMISSED') AS dismissed_violation_count
                FROM policies p
                JOIN policy_versions pv ON pv.policy_id = p.id AND pv.version = p.current_version
                LEFT JOIN violations v ON v.policy_id = p.id
                GROUP BY p.id, p.code, pv.name, pv.category, pv.severity, p.active, p.current_version
                ORDER BY violation_count DESC, p.code ASC
                """, (rs, rowNum) -> new PolicyMetricsDto(
                rs.getObject("policy_id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("category"),
                rs.getString("severity"),
                rs.getBoolean("active"),
                rs.getInt("current_version"),
                rs.getLong("violation_count"),
                rs.getLong("open_violation_count"),
                rs.getLong("confirmed_violation_count"),
                rs.getLong("dismissed_violation_count")
        ));
    }

    @Transactional(readOnly = true)
    public List<TrendBucketDto> getDailyTrends(int days) {
        int safeDays = Math.min(Math.max(1, days), 90);
        Instant since = LocalDate.now(ZoneOffset.UTC).minusDays(safeDays - 1L).atStartOfDay(ZoneOffset.UTC).toInstant();

        return jdbcTemplate.query("""
                WITH call_days AS (
                    SELECT
                        DATE_TRUNC('day', ingested_at AT TIME ZONE 'UTC')::date AS bucket_date,
                        COUNT(*) AS total_calls,
                        COUNT(*) FILTER (WHERE status = 'COMPLETED') AS completed_calls,
                        COUNT(*) FILTER (WHERE status = 'COMPLETED' AND compliance_outcome = 'COMPLIANT') AS compliant_calls,
                        COUNT(*) FILTER (WHERE compliance_outcome = 'NON_COMPLIANT') AS non_compliant_calls,
                        COUNT(*) FILTER (WHERE status = 'NEEDS_HUMAN_REVIEW') AS needs_human_review_calls
                    FROM audit_calls
                    WHERE ingested_at >= ?
                    GROUP BY bucket_date
                ),
                violation_days AS (
                    SELECT
                        DATE_TRUNC('day', created_at AT TIME ZONE 'UTC')::date AS bucket_date,
                        COUNT(*) AS violation_count
                    FROM violations
                    WHERE created_at >= ?
                    GROUP BY bucket_date
                )
                SELECT
                    COALESCE(cd.bucket_date, vd.bucket_date) AS bucket_date,
                    COALESCE(cd.total_calls, 0) AS total_calls,
                    COALESCE(cd.completed_calls, 0) AS completed_calls,
                    COALESCE(cd.compliant_calls, 0) AS compliant_calls,
                    COALESCE(cd.non_compliant_calls, 0) AS non_compliant_calls,
                    COALESCE(cd.needs_human_review_calls, 0) AS needs_human_review_calls,
                    COALESCE(vd.violation_count, 0) AS violation_count
                FROM call_days cd
                FULL OUTER JOIN violation_days vd ON cd.bucket_date = vd.bucket_date
                ORDER BY bucket_date ASC
                """, (rs, rowNum) -> {
            long completed = rs.getLong("completed_calls");
            long compliant = rs.getLong("compliant_calls");
            return new TrendBucketDto(
                    rs.getObject("bucket_date", LocalDate.class),
                    rs.getLong("total_calls"),
                    completed,
                    compliant,
                    rs.getLong("non_compliant_calls"),
                    rs.getLong("needs_human_review_calls"),
                    rs.getLong("violation_count"),
                    computeComplianceRate(compliant, completed)
            );
        }, Timestamp.from(since), Timestamp.from(since));
    }

    @Transactional(readOnly = true)
    public ActivityFeedDto getRecentActivity(int limit) {
        int safeLimit = Math.min(Math.max(1, limit), 50);

        List<RecentCallItem> recentCalls = jdbcTemplate.query("""
                SELECT
                    c.id AS call_id,
                    c.external_call_id,
                    a.name AS agent_name,
                    c.status,
                    c.compliance_outcome,
                    c.ingested_at,
                    c.completed_at,
                    COUNT(v.id) AS violation_count
                FROM audit_calls c
                JOIN agents a ON a.id = c.agent_id
                LEFT JOIN violations v ON v.call_id = c.id
                GROUP BY c.id, c.external_call_id, a.name, c.status, c.compliance_outcome, c.ingested_at, c.completed_at
                ORDER BY c.ingested_at DESC
                LIMIT ?
                """, (rs, rowNum) -> new RecentCallItem(
                rs.getObject("call_id", UUID.class),
                rs.getString("external_call_id"),
                rs.getString("agent_name"),
                rs.getString("status"),
                rs.getString("compliance_outcome"),
                rs.getLong("violation_count"),
                toInstant(rs.getTimestamp("ingested_at")),
                toInstant(rs.getTimestamp("completed_at"))
        ), safeLimit);

        List<RecentViolationItem> recentViolations = jdbcTemplate.query("""
                SELECT
                    v.id AS violation_id,
                    v.call_id,
                    c.external_call_id,
                    p.code AS policy_code,
                    v.severity,
                    v.review_status,
                    v.detection_source,
                    v.summary,
                    v.created_at
                FROM violations v
                JOIN audit_calls c ON c.id = v.call_id
                JOIN policies p ON p.id = v.policy_id
                ORDER BY v.created_at DESC
                LIMIT ?
                """, (rs, rowNum) -> new RecentViolationItem(
                rs.getObject("violation_id", UUID.class),
                rs.getObject("call_id", UUID.class),
                rs.getString("external_call_id"),
                rs.getString("policy_code"),
                rs.getString("severity"),
                rs.getString("review_status"),
                rs.getString("detection_source"),
                rs.getString("summary"),
                toInstant(rs.getTimestamp("created_at"))
        ), safeLimit);

        return new ActivityFeedDto(recentCalls, recentViolations);
    }

    private Instant toInstant(Timestamp ts) {
        return ts != null ? ts.toInstant() : null;
    }

    private record CallCounts(
            long totalCalls,
            long completedCalls,
            long pendingCalls,
            long needsHumanReviewCalls,
            long deadLetteredCalls,
            long compliantCalls,
            long nonCompliantCalls,
            long indeterminateCalls
    ) {
    }

    private record ViolationCounts(
            long totalViolations,
            long criticalViolations,
            long highViolations,
            long openReviewViolations
    ) {
    }

    public record DashboardSummaryDto(
            long totalCalls,
            long completedCalls,
            long pendingCalls,
            long needsHumanReviewCalls,
            long deadLetteredCalls,
            long compliantCalls,
            long nonCompliantCalls,
            long indeterminateCalls,
            Double complianceRate,
            double evaluationCoverage,
            long totalViolations,
            long criticalViolations,
            long highViolations,
            long openReviewViolations
    ) {
    }

    public record AgentMetricsDto(
            UUID agentId,
            String externalAgentId,
            String agentName,
            String domain,
            String modelVersion,
            long totalCalls,
            long completedCalls,
            long compliantCalls,
            long nonCompliantCalls,
            long needsHumanReviewCalls,
            Double complianceRate,
            double evaluationCoverage,
            long violationCount,
            long criticalViolationCount
    ) {
    }

    public record PolicyMetricsDto(
            UUID policyId,
            String code,
            String name,
            String category,
            String severity,
            boolean active,
            int currentVersion,
            long violationCount,
            long openViolationCount,
            long confirmedViolationCount,
            long dismissedViolationCount
    ) {
    }

    public record TrendBucketDto(
            LocalDate date,
            long totalCalls,
            long completedCalls,
            long compliantCalls,
            long nonCompliantCalls,
            long needsHumanReviewCalls,
            long violationCount,
            Double complianceRate
    ) {
    }

    public record ActivityFeedDto(
            List<RecentCallItem> recentCalls,
            List<RecentViolationItem> recentViolations
    ) {
    }

    public record RecentCallItem(
            UUID callId,
            String externalCallId,
            String agentName,
            String status,
            String complianceOutcome,
            long violationCount,
            Instant ingestedAt,
            Instant completedAt
    ) {
    }

    public record RecentViolationItem(
            UUID violationId,
            UUID callId,
            String externalCallId,
            String policyCode,
            String severity,
            String reviewStatus,
            String detectionSource,
            String summary,
            Instant createdAt
    ) {
    }
}

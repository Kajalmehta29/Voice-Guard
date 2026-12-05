package com.voiceguard.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.common.audit.AuditLogRepository;
import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.ingestion.CallTurnRepository;
import com.voiceguard.outbox.OutboxRelayService;
import com.voiceguard.policy.aggregator.AuditExecutionRepository;
import com.voiceguard.policy.aggregator.ViolationEntity;
import com.voiceguard.policy.aggregator.ViolationRepository;
import com.voiceguard.policy.ai.LlmEvaluatorPort;
import com.voiceguard.worker.CallProcessingWorker;
import com.voiceguard.worker.WorkerHeartbeatService;
import com.voiceguard.worker.WorkerStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class Phase5WorkflowAnalyticsMonitoringIntegrationTest {

    private static final String SEEDED_API_KEY = "vg_test_ingest_api_key_001";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16.8-alpine");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4.2-alpine")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    OutboxRelayService outboxRelayService;

    @Autowired
    CallProcessingWorker worker;

    @Autowired
    WorkerHeartbeatService heartbeatService;

    @Autowired
    AuditCallRepository callRepository;

    @Autowired
    CallTurnRepository turnRepository;

    @Autowired
    ViolationRepository violationRepository;

    @Autowired
    AuditExecutionRepository executionRepository;

    @Autowired
    AuditLogRepository auditLogRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    LlmEvaluatorPort llmEvaluator;

    @BeforeEach
    void resetMocks() {
        reset(llmEvaluator);
    }

    @Test
    @Order(1)
    void dashboardAnalyticsComputePureCompletedOnlyComplianceRateAndSeparateEvaluationCoverage() throws Exception {
        String auditorToken = loginAndGetToken("auditor@voiceguard.test", "auditor-test-password");

        // Empty state: complianceRate must be null (never 1.0 or 0.0 falsely), coverage 0.0
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCalls").value(0))
                .andExpect(jsonPath("$.completedCalls").value(0))
                .andExpect(jsonPath("$.complianceRate").doesNotExist())
                .andExpect(jsonPath("$.evaluationCoverage").value(0.0));

        // 1. COMPLETED + COMPLIANT
        UUID compliantCallId = ingestCall("p5-dash-compliant", "bfsi-agent-alpha", List.of(
                Map.of("speaker", "AGENT", "text", "Hello, I am an AI voice assistant and this call is recorded for compliance. Approvals follow underwriting.", "timestampMs", 0)
        ));
        relayAndProcess();

        // 2. COMPLETED + NON_COMPLIANT (deterministic + contextual violations)
        UUID violatingCallId = ingestCall("p5-dash-violating", "bfsi-agent-beta", List.of(
                Map.of("speaker", "AGENT", "text", "Your personal loan is 100% guaranteed. Please share your OTP right now and sign right now without reading the terms.", "timestampMs", 0)
        ));
        relayAndProcess();

        // 3. NEEDS_HUMAN_REVIEW + NON_COMPLIANT (malformed AI response, deterministic violation preserved)
        doReturn(new LlmEvaluatorPort.LlmEvaluationResponse("mock-bad", "bad-v1", "NOT_JSON{{{", 5))
                .when(llmEvaluator).evaluate(any());
        ingestCall("p5-dash-review-noncomp", "bfsi-agent-beta", List.of(
                Map.of("speaker", "AGENT", "text", "This call is recorded. Your approval is 100% guaranteed.", "timestampMs", 0)
        ));
        relayAndProcess();

        // 4. NEEDS_HUMAN_REVIEW + INDETERMINATE (malformed AI response, no deterministic violation)
        ingestCall("p5-dash-review-indet", "bfsi-agent-alpha", List.of(
                Map.of("speaker", "AGENT", "text", "Hello, this call is recorded for compliance purposes.", "timestampMs", 0)
        ));
        relayAndProcess();

        reset(llmEvaluator);

        // 5. INGESTED + PENDING (not relayed yet)
        ingestCall("p5-dash-pending", "bfsi-agent-alpha", List.of(
                Map.of("speaker", "AGENT", "text", "This call is recorded. Checking application status.", "timestampMs", 0)
        ));

        // Verify pure completed-only math: 2 COMPLETED (1 COMPLIANT, 1 NON_COMPLIANT) out of 5 total
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCalls").value(5))
                .andExpect(jsonPath("$.completedCalls").value(2))
                .andExpect(jsonPath("$.pendingCalls").value(1))
                .andExpect(jsonPath("$.needsHumanReviewCalls").value(2))
                .andExpect(jsonPath("$.deadLetteredCalls").value(0))
                .andExpect(jsonPath("$.compliantCalls").value(1))
                .andExpect(jsonPath("$.nonCompliantCalls").value(2))
                .andExpect(jsonPath("$.indeterminateCalls").value(1))
                .andExpect(jsonPath("$.complianceRate").value(0.5))
                .andExpect(jsonPath("$.evaluationCoverage").value(0.4))
                .andExpect(jsonPath("$.totalViolations").value(5))
                .andExpect(jsonPath("$.criticalViolations").value(3))
                .andExpect(jsonPath("$.openReviewViolations").value(5));

        // Verify agent breakdown, policy breakdown, trends, activity
        mockMvc.perform(get("/api/v1/dashboard/agents")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        mockMvc.perform(get("/api/v1/dashboard/policies")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(org.hamcrest.Matchers.greaterThanOrEqualTo(7)));

        mockMvc.perform(get("/api/v1/dashboard/trends?days=7")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].totalCalls").value(5))
                .andExpect(jsonPath("$[0].complianceRate").value(0.5));

        mockMvc.perform(get("/api/v1/dashboard/activity?limit=10")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recentCalls.length()").value(5))
                .andExpect(jsonPath("$.recentViolations.length()").value(5));

        // Verify enriched call detail includes reproducible executions + violations, and call filtering works
        mockMvc.perform(get("/api/v1/calls/{callId}", violatingCallId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.executions.length()").value(1))
                .andExpect(jsonPath("$.executions[0].evaluatorVersion").value("voiceguard-engine-1.0.0"))
                .andExpect(jsonPath("$.executions[0].policyBundleSha256").isNotEmpty())
                .andExpect(jsonPath("$.violations.length()").value(4));

        mockMvc.perform(get("/api/v1/calls?status=COMPLETED&outcome=COMPLIANT")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].callId").value(compliantCallId.toString()));
    }

    @Test
    @Order(2)
    void violationListingRbacRawAccessAndImmutableHumanReviewWorkflowWorkEndToEnd() throws Exception {
        String auditorToken = loginAndGetToken("auditor@voiceguard.test", "auditor-test-password");
        String reviewerToken = loginAndGetToken("reviewer@voiceguard.test", "reviewer-test-password");
        String adminToken = loginAndGetToken("admin@voiceguard.test", "admin-test-password");

        UUID callId = ingestCall("p5-review-call-" + UUID.randomUUID(), "bfsi-agent-review", List.of(
                Map.of("speaker", "AGENT", "text", "This call is recorded. Call me on +91 9876543210 and share your OTP immediately.", "timestampMs", 0)
        ));
        relayAndProcess();

        List<ViolationEntity> callViolations = violationRepository.findByCallIdOrderByCreatedAtAsc(callId);
        assertThat(callViolations).hasSize(1);
        UUID violationId = callViolations.getFirst().getId();

        // Filter listing by callId + severity + reviewStatus
        mockMvc.perform(get("/api/v1/violations")
                        .param("callId", callId.toString())
                        .param("severity", "CRITICAL")
                        .param("reviewStatus", "OPEN")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].violationId").value(violationId.toString()))
                .andExpect(jsonPath("$.content[0].policyCode").value("BFSI_UNAUTHORIZED_CREDENTIAL_SOLICITATION"));

        // AUDITOR gets redacted view (no rawText) and 403 on includeRaw=true
        mockMvc.perform(get("/api/v1/violations/{id}", violationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rawIncluded").value(false))
                .andExpect(jsonPath("$.anchorTurn.redactedText").value(org.hamcrest.Matchers.containsString("[REDACTED_PHONE]")))
                .andExpect(jsonPath("$.anchorTurn.rawText").doesNotExist());

        mockMvc.perform(get("/api/v1/violations/{id}?includeRaw=true", violationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("RAW_TRANSCRIPT_FORBIDDEN"));

        // REVIEWER gets rawText on includeRaw=true and triggers RAW_TRANSCRIPT_ACCESSED audit log
        mockMvc.perform(get("/api/v1/violations/{id}?includeRaw=true", violationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rawIncluded").value(true))
                .andExpect(jsonPath("$.anchorTurn.rawText").value(org.hamcrest.Matchers.containsString("+91 9876543210")));

        assertThat(auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc("VIOLATION", violationId.toString()))
                .anyMatch(l -> l.getAction().equals("RAW_TRANSCRIPT_ACCESSED"));

        // AUDITOR cannot submit review (403)
        mockMvc.perform(post("/api/v1/violations/{id}/reviews", violationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newStatus\":\"CONFIRMED\",\"resolutionNote\":\"Trying as auditor\"}"))
                .andExpect(status().isForbidden());

        // Blank note or reverting to OPEN rejected with 422
        mockMvc.perform(post("/api/v1/violations/{id}/reviews", violationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newStatus\":\"CONFIRMED\",\"resolutionNote\":\"   \"}"))
                .andExpect(status().isUnprocessableEntity());

        mockMvc.perform(post("/api/v1/violations/{id}/reviews", violationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newStatus\":\"OPEN\",\"resolutionNote\":\"Cannot reopen as OPEN\"}"))
                .andExpect(status().isUnprocessableEntity());

        // REVIEWER transitions OPEN -> IN_REVIEW
        mockMvc.perform(post("/api/v1/violations/{id}/reviews", violationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newStatus\":\"IN_REVIEW\",\"resolutionNote\":\"Assigned for secondary fraud check\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reviewStatus").value("IN_REVIEW"))
                .andExpect(jsonPath("$.reviews.length()").value(1));

        // ADMIN transitions IN_REVIEW -> CONFIRMED
        MvcResult confirmRes = mockMvc.perform(post("/api/v1/violations/{id}/reviews", violationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newStatus\":\"CONFIRMED\",\"resolutionNote\":\"Confirmed critical OTP solicitation breach\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reviewStatus").value("CONFIRMED"))
                .andExpect(jsonPath("$.reviews.length()").value(2))
                .andExpect(jsonPath("$.reviews[0].previousStatus").value("OPEN"))
                .andExpect(jsonPath("$.reviews[0].newStatus").value("IN_REVIEW"))
                .andExpect(jsonPath("$.reviews[1].previousStatus").value("IN_REVIEW"))
                .andExpect(jsonPath("$.reviews[1].newStatus").value("CONFIRMED"))
                .andReturn();

        UUID reviewId = UUID.fromString(
                objectMapper.readTree(confirmRes.getResponse().getContentAsString())
                        .get("reviews").get(0).get("reviewId").asText()
        );

        // Verify PostgreSQL append-only immutability on violation_reviews
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE violation_reviews SET resolution_note = 'tampered' WHERE id = ?", reviewId))
                .isInstanceOf(DataAccessException.class)
                .rootCause()
                .hasMessageContaining("append-only");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM violation_reviews WHERE id = ?", reviewId))
                .isInstanceOf(DataAccessException.class)
                .rootCause()
                .hasMessageContaining("append-only");
    }

    @Test
    @Order(3)
    void monitoringAndAuditLogApisExposeLiveQueueWorkersLatencyAndFilteredLogs() throws Exception {
        String auditorToken = loginAndGetToken("auditor@voiceguard.test", "auditor-test-password");

        heartbeatService.recordHeartbeat(WorkerStatus.ACTIVE);

        mockMvc.perform(get("/api/v1/monitoring/queue")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.redisReachable").value(true))
                .andExpect(jsonPath("$.outboxPublished").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.callsByStatus.COMPLETED").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));

        mockMvc.perform(get("/api/v1/monitoring/workers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$[0].stale").value(false));

        mockMvc.perform(get("/api/v1/monitoring/latency")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.executionCount").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.p50TotalLatencyMs").isNumber())
                .andExpect(jsonPath("$.p95TotalLatencyMs").isNumber())
                .andExpect(jsonPath("$.p99TotalLatencyMs").isNumber());

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("entityType", "VIOLATION")
                        .param("action", "VIOLATION_REVIEWED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(org.hamcrest.Matchers.greaterThanOrEqualTo(2)))
                .andExpect(jsonPath("$.content[0].action").value("VIOLATION_REVIEWED"));
    }

    @Test
    @Order(4)
    void rawTranscriptRetentionPurgeClearsRawTextWhilePreservingRedactedTextAndViolations() throws Exception {
        String reviewerToken = loginAndGetToken("reviewer@voiceguard.test", "reviewer-test-password");
        String adminToken = loginAndGetToken("admin@voiceguard.test", "admin-test-password");

        UUID agedCallId = ingestCall("p5-retention-" + UUID.randomUUID(), "bfsi-agent-retention", List.of(
                Map.of("speaker", "AGENT", "text", "This call is recorded. My PAN ABCDE1234F and phone +91 9876543210; approval is 100% guaranteed.", "timestampMs", 0)
        ));
        relayAndProcess();

        // REVIEWER cannot trigger retention purge (403)
        mockMvc.perform(post("/api/v1/monitoring/retention/purge?olderThanDays=30")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(status().isForbidden());

        // Recent call is NOT purged when olderThanDays=30
        mockMvc.perform(post("/api/v1/monitoring/retention/purge?olderThanDays=30")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.purgedCalls").value(0));

        // Age the call 31 days past retention window
        Instant thirtyOneDaysAgo = Instant.now().minus(31, ChronoUnit.DAYS);
        jdbcTemplate.update(
                "UPDATE audit_calls SET ingested_at = ?, completed_at = ? WHERE id = ?",
                Timestamp.from(thirtyOneDaysAgo),
                Timestamp.from(thirtyOneDaysAgo),
                agedCallId
        );

        // Trigger purge as ADMIN
        mockMvc.perform(post("/api/v1/monitoring/retention/purge?olderThanDays=30")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.purgedCalls").value(1))
                .andExpect(jsonPath("$.purgedTurns").value(1));

        // Verify raw_text is NULL and raw_purged_at is set, while redacted_text, violations, and executions remain intact
        AuditCallEntity purgedCall = callRepository.findById(agedCallId).orElseThrow();
        assertThat(purgedCall.getRawPurgedAt()).isNotNull();

        List<CallTurnEntity> turns = turnRepository.findByCallIdOrderByTurnIndexAsc(agedCallId);
        assertThat(turns).hasSize(1);
        assertThat(turns.getFirst().getRawText()).isNull();
        assertThat(turns.getFirst().getRedactedText())
                .contains("[REDACTED_PAN]")
                .contains("[REDACTED_PHONE]")
                .doesNotContain("ABCDE1234F")
                .doesNotContain("9876543210");

        assertThat(violationRepository.findByCallIdOrderByCreatedAtAsc(agedCallId)).isNotEmpty();
        assertThat(executionRepository.findByCallIdOrderByStartedAtDesc(agedCallId)).hasSize(1);

        // Privileged call detail with includeRaw=true reflects purged state cleanly
        mockMvc.perform(get("/api/v1/calls/{id}?includeRaw=true", agedCallId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rawPurgedAt").isNotEmpty())
                .andExpect(jsonPath("$.turns[0].rawText").doesNotExist())
                .andExpect(jsonPath("$.turns[0].redactedText").isNotEmpty());

        assertThat(auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc("RETENTION_POLICY", "RAW_TRANSCRIPTS"))
                .anyMatch(l -> l.getAction().equals("RAW_TRANSCRIPTS_PURGED"));
    }

    private UUID ingestCall(String externalCallId, String agentId, List<Map<String, Object>> turns) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "externalCallId", externalCallId,
                "agentId", agentId,
                "agentName", "Agent " + agentId,
                "turns", turns
        ));

        MvcResult result = mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-" + externalCallId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return UUID.fromString(json.get("callId").asText());
    }

    private void relayAndProcess() {
        outboxRelayService.relayPendingBatch();
        int processed = worker.pollAndProcessOnce();
        assertThat(processed).isGreaterThanOrEqualTo(1);
    }

    private String loginAndGetToken(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
    }
}

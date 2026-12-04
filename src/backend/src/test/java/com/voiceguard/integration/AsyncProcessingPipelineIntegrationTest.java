package com.voiceguard.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.common.audit.AuditLogRepository;
import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;
import com.voiceguard.outbox.OutboxEventRepository;
import com.voiceguard.outbox.OutboxEventWriter;
import com.voiceguard.outbox.OutboxRelayService;
import com.voiceguard.outbox.OutboxStatus;
import com.voiceguard.worker.CallAuditProcessor;
import com.voiceguard.worker.CallProcessingTransactionHelper;
import com.voiceguard.worker.CallProcessingWorker;
import com.voiceguard.worker.DeadLetterJobRepository;
import com.voiceguard.worker.DeadLetterStatus;
import com.voiceguard.worker.NonRetryableProcessingException;
import com.voiceguard.worker.RedisStreamGateway;
import com.voiceguard.worker.StreamJobMessage;
import com.voiceguard.worker.TransientProcessingException;
import com.voiceguard.worker.WorkerHeartbeatRepository;
import com.voiceguard.worker.WorkerHeartbeatService;
import com.voiceguard.worker.WorkerStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("test")
class AsyncProcessingPipelineIntegrationTest {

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

    @TestConfiguration
    static class ProcessorTestConfig {
        @Bean
        @Primary
        ConfigurableTestCallProcessor configurableTestCallProcessor() {
            return new ConfigurableTestCallProcessor();
        }
    }

    static class ConfigurableTestCallProcessor implements CallAuditProcessor {
        private final Map<UUID, BiFunction<AuditCallEntity, Integer, ProcessingResult>> perCallHandlers = new ConcurrentHashMap<>();
        private final Map<UUID, AtomicInteger> invocationCounts = new ConcurrentHashMap<>();

        void setHandler(UUID callId, BiFunction<AuditCallEntity, Integer, ProcessingResult> handler) {
            perCallHandlers.put(callId, handler);
        }

        int getInvocationCount(UUID callId) {
            return invocationCounts.getOrDefault(callId, new AtomicInteger(0)).get();
        }

        void resetAll() {
            perCallHandlers.clear();
            invocationCounts.clear();
        }

        @Override
        public ProcessingResult process(AuditCallEntity call, int attemptNumber) {
            invocationCounts.computeIfAbsent(call.getId(), k -> new AtomicInteger(0)).incrementAndGet();
            var handler = perCallHandlers.get(call.getId());
            if (handler != null) {
                return handler.apply(call, attemptNumber);
            }
            return ProcessingResult.completed(ComplianceOutcome.COMPLIANT);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AuditCallRepository callRepository;

    @Autowired
    private OutboxEventRepository outboxRepository;

    @Autowired
    private OutboxRelayService outboxRelayService;

    @Autowired
    private CallProcessingWorker worker;

    @MockitoSpyBean
    private CallProcessingTransactionHelper txHelper;

    @Autowired
    private DeadLetterJobRepository dlqRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private WorkerHeartbeatService heartbeatService;

    @Autowired
    private WorkerHeartbeatRepository heartbeatRepository;

    @Autowired
    private ConfigurableTestCallProcessor testProcessor;

    @MockitoSpyBean
    private RedisStreamGateway streamGateway;

    @BeforeEach
    void setUp() {
        reset(streamGateway, txHelper);
        testProcessor.resetAll();
        worker.resetAutoClaimCursor();
        streamGateway.ensureConsumerGroup();
    }

    @Test
    void outboxRelayAndWorkerCompleteCallAndAcknowledgeAfterCommit() throws Exception {
        UUID callId = ingestCall("ext-happy-" + UUID.randomUUID());

        assertThat(callRepository.findById(callId).orElseThrow().getStatus()).isEqualTo(CallStatus.INGESTED);

        int published = outboxRelayService.relayPendingBatch();
        assertThat(published).isGreaterThanOrEqualTo(1);
        assertThat(callRepository.findById(callId).orElseThrow().getStatus()).isEqualTo(CallStatus.QUEUED);

        var outboxEvents = outboxRepository.findByAggregateTypeAndAggregateIdOrderByCreatedAtAsc(
                OutboxEventWriter.AGGREGATE_AUDIT_CALL, callId
        );
        assertThat(outboxEvents).hasSize(1);
        assertThat(outboxEvents.getFirst().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);

        int processed = worker.pollAndProcessOnce();
        assertThat(processed).isGreaterThanOrEqualTo(1);

        AuditCallEntity completed = callRepository.findById(callId).orElseThrow();
        assertThat(completed.getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(completed.getComplianceOutcome()).isEqualTo(ComplianceOutcome.COMPLIANT);
        assertThat(completed.getAttemptCount()).isEqualTo(1);
        assertThat(completed.getCompletedAt()).isNotNull();

        assertThat(streamGateway.getQueueDepth().pendingCount()).isZero();
        assertThat(auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc("AUDIT_CALL", callId.toString()))
                .anyMatch(e -> "CALL_PROCESSED".equals(e.getAction()));
    }

    @Test
    void redisOutageDuringOutboxRelayPreservesPendingEventAndRecoversAutomatically() throws Exception {
        UUID callId = ingestCall("ext-outage-" + UUID.randomUUID());

        doThrow(new RedisConnectionFailureException("Simulated Redis outage"))
                .when(streamGateway).publishAuditJob(any(), any(), anyInt(), anyString());

        int publishedDuringOutage = outboxRelayService.relayPendingBatch();
        assertThat(publishedDuringOutage).isZero();

        assertThat(callRepository.findById(callId).orElseThrow().getStatus()).isEqualTo(CallStatus.INGESTED);
        var outboxDuringOutage = outboxRepository.findByAggregateTypeAndAggregateIdOrderByCreatedAtAsc(
                OutboxEventWriter.AGGREGATE_AUDIT_CALL, callId
        );
        assertThat(outboxDuringOutage).hasSize(1);
        assertThat(outboxDuringOutage.getFirst().getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(outboxDuringOutage.getFirst().getRetryCount()).isEqualTo(1);

        reset(streamGateway);
        Thread.sleep(100);

        int recoveredPublished = outboxRelayService.relayPendingBatch();
        assertThat(recoveredPublished).isGreaterThanOrEqualTo(1);

        worker.pollAndProcessOnce();
        AuditCallEntity recovered = callRepository.findById(callId).orElseThrow();
        assertThat(recovered.getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(recovered.getComplianceOutcome()).isEqualTo(ComplianceOutcome.COMPLIANT);
    }

    @Test
    void duplicateRedisDeliveryIsSkippedIdempotentlyWithoutReprocessing() throws Exception {
        UUID callId = ingestCall("ext-dup-msg-" + UUID.randomUUID());
        outboxRelayService.relayPendingBatch();

        streamGateway.publishAuditJob(UUID.randomUUID(), callId, 1, OutboxEventWriter.EVENT_CALL_INGESTED);

        worker.pollAndProcessOnce();
        worker.pollAndProcessOnce();

        assertThat(testProcessor.getInvocationCount(callId)).isEqualTo(1);
        assertThat(callRepository.findById(callId).orElseThrow().getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(streamGateway.getQueueDepth().pendingCount()).isZero();
    }

    @Test
    void crashedWorkerStalePendingMessageIsReclaimedViaXautoclaimAndCompleted() throws Exception {
        UUID callId = ingestCall("ext-crash-" + UUID.randomUUID());
        outboxRelayService.relayPendingBatch();

        List<StreamJobMessage> workerAMessages = streamGateway.readGroup("worker-crashed-A", 10);
        StreamJobMessage crashedMsg = workerAMessages.stream()
                .filter(m -> m.callId().equals(callId))
                .findFirst()
                .orElseThrow();

        var claim = txHelper.claimForProcessing(
                crashedMsg.callId(), crashedMsg.processingGeneration(), crashedMsg.recordId().getValue(),
                "worker-crashed-A", false
        );
        assertThat(claim.status()).isEqualTo(CallProcessingTransactionHelper.ClaimOutcome.ClaimStatus.CLAIMED);
        assertThat(callRepository.findById(callId).orElseThrow().getStatus()).isEqualTo(CallStatus.PROCESSING);
        assertThat(streamGateway.getQueueDepth().pendingCount()).isGreaterThanOrEqualTo(1);

        Thread.sleep(220);

        int reclaimed = worker.reclaimAndProcessStalePending("worker-recovery-B", Duration.ofMillis(150));
        assertThat(reclaimed).isGreaterThanOrEqualTo(1);

        AuditCallEntity finalCall = callRepository.findById(callId).orElseThrow();
        assertThat(finalCall.getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(finalCall.getAttemptCount()).isEqualTo(2);
        assertThat(streamGateway.getQueueDepth().pendingCount()).isZero();
        assertThat(auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc("AUDIT_CALL", callId.toString()))
                .anyMatch(e -> "CALL_CRASH_RECOVERED".equals(e.getAction()));
    }

    @Test
    void xautoclaimCursorAdvancesPastFreshPendingMessagesToReclaimStaleMessageWithoutStarvation() throws Exception {
        UUID fresh1 = ingestCall("ext-fresh-1-" + UUID.randomUUID());
        UUID fresh2 = ingestCall("ext-fresh-2-" + UUID.randomUUID());
        UUID fresh3 = ingestCall("ext-fresh-3-" + UUID.randomUUID());
        UUID staleTarget = ingestCall("ext-stale-4-" + UUID.randomUUID());

        outboxRelayService.relayPendingBatch();

        // Read all 4 into PEL in order: fresh1, fresh2, fresh3, staleTarget
        List<StreamJobMessage> pendingBatch = new ArrayList<>();
        while (pendingBatch.size() < 4) {
            List<StreamJobMessage> chunk = streamGateway.readGroup("worker-mixed-A", 10);
            if (chunk.isEmpty()) {
                break;
            }
            pendingBatch.addAll(chunk);
        }
        assertThat(pendingBatch).hasSize(4);

        StreamJobMessage staleMsg = pendingBatch.stream()
                .filter(m -> m.callId().equals(staleTarget))
                .findFirst()
                .orElseThrow();
        List<StreamJobMessage> freshMsgs = pendingBatch.stream()
                .filter(m -> !m.callId().equals(staleTarget))
                .toList();

        // Mark staleTarget as PROCESSING by crashed worker
        txHelper.claimForProcessing(
                staleMsg.callId(), staleMsg.processingGeneration(), staleMsg.recordId().getValue(),
                "worker-mixed-A", false
        );

        // Wait past minIdle (150ms) so staleTarget becomes stale, then refresh idle timers on the 3 earlier entries
        Thread.sleep(220);
        for (StreamJobMessage fm : freshMsgs) {
            assertThat(streamGateway.renewMessageLease("worker-live-fresh", fm.recordId())).isTrue();
        }

        // Run XAUTOCLAIM with small batchSize=2 (< 3 fresh entries ahead of staleTarget)
        int reclaimed = worker.reclaimAndProcessStalePending("worker-recovery-cursor", Duration.ofMillis(150), 2);
        assertThat(reclaimed).isEqualTo(1);

        // Stale message behind the 3 fresh entries was reclaimed and completed; fresh entries were NOT touched
        assertThat(callRepository.findById(staleTarget).orElseThrow().getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(callRepository.findById(fresh1).orElseThrow().getStatus()).isEqualTo(CallStatus.QUEUED);
        assertThat(callRepository.findById(fresh2).orElseThrow().getStatus()).isEqualTo(CallStatus.QUEUED);
        assertThat(callRepository.findById(fresh3).orElseThrow().getStatus()).isEqualTo(CallStatus.QUEUED);

        // Acknowledge remaining test messages so PEL returns clean for subsequent tests
        for (StreamJobMessage fm : freshMsgs) {
            streamGateway.acknowledge(fm.recordId());
        }
    }

    @Test
    void healthySlowWorkerRenewingLeaseIsNotFalselyReclaimedByRecoveryWorker() throws Exception {
        UUID callId = ingestCall("ext-slow-healthy-" + UUID.randomUUID());
        CountDownLatch insideProcessor = new CountDownLatch(1);
        CountDownLatch allowFinish = new CountDownLatch(1);

        testProcessor.setHandler(callId, (call, attempt) -> {
            insideProcessor.countDown();
            try {
                allowFinish.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return CallAuditProcessor.ProcessingResult.completed(ComplianceOutcome.COMPLIANT);
        });

        outboxRelayService.relayPendingBatch();

        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> slowWorkerFuture = exec.submit(() -> worker.pollAndProcessOnce("worker-healthy-slow"));
            assertThat(insideProcessor.await(5, TimeUnit.SECONDS)).isTrue();

            // Sleep LONGER than claimIdleMs (150ms) while healthy worker renews lease every 45ms
            Thread.sleep(260);

            // Second worker runs XAUTOCLAIM -> must claim 0 because healthy worker kept lease fresh
            int reclaimed = worker.reclaimAndProcessStalePending("worker-watcher-B", Duration.ofMillis(150), 5);
            assertThat(reclaimed).isZero();

            // Allow healthy worker to finish
            allowFinish.countDown();
            assertThat(slowWorkerFuture.get(5, TimeUnit.SECONDS)).isGreaterThanOrEqualTo(1);

            AuditCallEntity done = callRepository.findById(callId).orElseThrow();
            assertThat(done.getStatus()).isEqualTo(CallStatus.COMPLETED);
            assertThat(done.getAttemptCount()).isEqualTo(1);
            assertThat(testProcessor.getInvocationCount(callId)).isEqualTo(1);
            assertThat(streamGateway.getQueueDepth().pendingCount()).isZero();
        } finally {
            exec.shutdownNow();
        }
    }

    @Test
    void postgresCommitFailureLeavesRedisMessagePendingWithoutAckAndRecovers() throws Exception {
        UUID callId = ingestCall("ext-db-fail-" + UUID.randomUUID());
        outboxRelayService.relayPendingBatch();

        // Simulate PostgreSQL failure right when committing outcome
        doThrow(new DataAccessResourceFailureException("Simulated PostgreSQL commit failure"))
                .when(txHelper).commitSuccess(any(), anyInt(), anyInt(), anyString(), any());

        worker.pollAndProcessOnce("worker-db-fail");

        // DB commit failed -> message MUST remain pending (unacknowledged) in Redis PEL
        assertThat(callRepository.findById(callId).orElseThrow().getStatus()).isEqualTo(CallStatus.PROCESSING);
        assertThat(streamGateway.getQueueDepth().pendingCount()).isGreaterThanOrEqualTo(1);

        // Restore PostgreSQL and recover via XAUTOCLAIM
        reset(txHelper);
        Thread.sleep(200);

        int reclaimed = worker.reclaimAndProcessStalePending("worker-db-recover", Duration.ofMillis(150));
        assertThat(reclaimed).isGreaterThanOrEqualTo(1);

        AuditCallEntity recovered = callRepository.findById(callId).orElseThrow();
        assertThat(recovered.getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(recovered.getAttemptCount()).isEqualTo(2);
        assertThat(streamGateway.getQueueDepth().pendingCount()).isZero();
    }

    @Test
    void postCommitXackFailureDeduplicatesRedeliveryAndAcknowledgesWithoutReprocessing() throws Exception {
        UUID callId = ingestCall("ext-xack-fail-" + UUID.randomUUID());
        outboxRelayService.relayPendingBatch();

        // PostgreSQL commits cleanly, then Redis XACK fails
        doThrow(new RedisConnectionFailureException("Simulated Redis XACK network drop"))
                .when(streamGateway).acknowledge(any());

        worker.pollAndProcessOnce("worker-xack-drop");

        // Call IS durably COMPLETED in PostgreSQL, executed once, but message remains pending in Redis PEL
        assertThat(callRepository.findById(callId).orElseThrow().getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(testProcessor.getInvocationCount(callId)).isEqualTo(1);
        assertThat(streamGateway.getQueueDepth().pendingCount()).isGreaterThanOrEqualTo(1);

        // Restore Redis connectivity and run XAUTOCLAIM redelivery
        reset(streamGateway);
        Thread.sleep(200);

        worker.reclaimAndProcessStalePending("worker-xack-recover", Duration.ofMillis(150));

        // Processor MUST NOT have executed a second time; pending message MUST now be acknowledged
        assertThat(testProcessor.getInvocationCount(callId)).isEqualTo(1);
        assertThat(callRepository.findById(callId).orElseThrow().getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(streamGateway.getQueueDepth().pendingCount()).isZero();
    }

    @Test
    void sensitiveDetailsInExceptionMessagesNeverLeakToAuditCallsDlqOrApi() throws Exception {
        UUID callId = ingestCall("ext-pii-err-" + UUID.randomUUID());
        String leakedPhone = "9876543210";
        String leakedAccount = "123456789012";
        String leakedOtp = "654321";
        String leakedExcerpt = "Your loan is 100% guaranteed today";

        testProcessor.setHandler(callId, (call, attempt) -> {
            throw new NonRetryableProcessingException(
                    "PROVIDER_TIMEOUT",
                    "Upstream parser choked on phone +91 " + leakedPhone
                            + " account number " + leakedAccount
                            + " OTP " + leakedOtp
                            + " excerpt: '" + leakedExcerpt + "'"
            );
        });

        outboxRelayService.relayPendingBatch();
        worker.pollAndProcessOnce();

        AuditCallEntity deadCall = callRepository.findById(callId).orElseThrow();
        assertThat(deadCall.getStatus()).isEqualTo(CallStatus.DEAD_LETTERED);
        assertThat(deadCall.getLastErrorCode()).isEqualTo("PROVIDER_TIMEOUT");
        assertThat(deadCall.getLastErrorMessage())
                .isEqualTo("External evaluation provider timed out before completing")
                .doesNotContain(leakedPhone, leakedAccount, leakedOtp, leakedExcerpt);

        var dlqJobs = dlqRepository.findByCallIdOrderByCreatedAtDesc(callId);
        assertThat(dlqJobs).hasSize(1);
        assertThat(dlqJobs.getFirst().getFailureReason())
                .isEqualTo("External evaluation provider timed out before completing")
                .doesNotContain(leakedPhone, leakedAccount, leakedOtp, leakedExcerpt);
        assertThat(objectMapper.writeValueAsString(dlqJobs.getFirst().getPayloadJson()))
                .doesNotContain(leakedPhone, leakedAccount, leakedOtp, leakedExcerpt);

        // Verify DLQ REST API response cannot expose sensitive exception details
        String adminToken = login("admin@voiceguard.test", "admin-test-password");
        MvcResult apiRes = mockMvc.perform(get("/api/v1/monitoring/dlq?status=OPEN")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        String apiBody = apiRes.getResponse().getContentAsString();
        assertThat(apiBody)
                .contains("External evaluation provider timed out before completing")
                .doesNotContain(leakedPhone, leakedAccount, leakedOtp, leakedExcerpt);

        String auditJson = objectMapper.writeValueAsString(
                auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc("AUDIT_CALL", callId.toString())
        );
        assertThat(auditJson).doesNotContain(leakedPhone, leakedAccount, leakedOtp, leakedExcerpt);
    }

    @Test
    void transientFailuresRetryWithBackoffAndRecoverOnThirdAttempt() throws Exception {
        UUID callId = ingestCall("ext-retry-" + UUID.randomUUID());
        testProcessor.setHandler(callId, (call, attempt) -> {
            if (attempt < 3) {
                throw new TransientProcessingException("PROVIDER_TIMEOUT", "Simulated timeout on attempt " + attempt);
            }
            return CallAuditProcessor.ProcessingResult.completed(ComplianceOutcome.NON_COMPLIANT);
        });

        outboxRelayService.relayPendingBatch();
        worker.pollAndProcessOnce();
        AuditCallEntity after1 = callRepository.findById(callId).orElseThrow();
        assertThat(after1.getStatus()).isEqualTo(CallStatus.RETRY_SCHEDULED);
        assertThat(after1.getAttemptCount()).isEqualTo(1);

        Thread.sleep(100);
        outboxRelayService.relayPendingBatch();
        worker.pollAndProcessOnce();
        AuditCallEntity after2 = callRepository.findById(callId).orElseThrow();
        assertThat(after2.getStatus()).isEqualTo(CallStatus.RETRY_SCHEDULED);
        assertThat(after2.getAttemptCount()).isEqualTo(2);

        Thread.sleep(160);
        outboxRelayService.relayPendingBatch();
        worker.pollAndProcessOnce();
        AuditCallEntity after3 = callRepository.findById(callId).orElseThrow();
        assertThat(after3.getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(after3.getComplianceOutcome()).isEqualTo(ComplianceOutcome.NON_COMPLIANT);
        assertThat(after3.getAttemptCount()).isEqualTo(3);
    }

    @Test
    void retryExhaustionDeadLettersCallAndAdminRequeueRecoversItEndToEnd() throws Exception {
        UUID callId = ingestCall("ext-dlq-" + UUID.randomUUID());
        testProcessor.setHandler(callId, (call, attempt) -> {
            throw new TransientProcessingException("PROVIDER_UNAVAILABLE", "Downstream unavailable");
        });

        long dlqStreamBefore = streamGateway.getQueueDepth().dlqLength();

        for (int i = 0; i < 3; i++) {
            outboxRelayService.relayPendingBatch();
            worker.pollAndProcessOnce();
            if (i < 2) {
                Thread.sleep(180);
            }
        }

        AuditCallEntity deadCall = callRepository.findById(callId).orElseThrow();
        assertThat(deadCall.getStatus()).isEqualTo(CallStatus.DEAD_LETTERED);
        assertThat(deadCall.getAttemptCount()).isEqualTo(3);

        var dlqJobs = dlqRepository.findByCallIdOrderByCreatedAtDesc(callId);
        assertThat(dlqJobs).hasSize(1);
        UUID dlqJobId = dlqJobs.getFirst().getId();
        assertThat(dlqJobs.getFirst().getStatus()).isEqualTo(DeadLetterStatus.OPEN);
        assertThat(streamGateway.getQueueDepth().dlqLength()).isGreaterThan(dlqStreamBefore);

        String auditorToken = login("auditor@voiceguard.test", "auditor-test-password");
        String reviewerToken = login("reviewer@voiceguard.test", "reviewer-test-password");
        String adminToken = login("admin@voiceguard.test", "admin-test-password");

        mockMvc.perform(get("/api/v1/monitoring/dlq?status=OPEN")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/monitoring/dlq?status=OPEN")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].callId").value(callId.toString()));

        mockMvc.perform(post("/api/v1/monitoring/dlq/" + dlqJobId + "/requeue")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(status().isForbidden());

        testProcessor.setHandler(callId, (call, attempt) ->
                CallAuditProcessor.ProcessingResult.completed(ComplianceOutcome.COMPLIANT));

        mockMvc.perform(post("/api/v1/monitoring/dlq/" + dlqJobId + "/requeue")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REQUEUED"))
                .andExpect(jsonPath("$.requeuedBy").value("admin@voiceguard.test"));

        assertThat(callRepository.findById(callId).orElseThrow().getProcessingGeneration()).isEqualTo(2);

        outboxRelayService.relayPendingBatch();
        worker.pollAndProcessOnce();

        AuditCallEntity recovered = callRepository.findById(callId).orElseThrow();
        assertThat(recovered.getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(recovered.getComplianceOutcome()).isEqualTo(ComplianceOutcome.COMPLIANT);
        assertThat(auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc("DEAD_LETTER_JOB", dlqJobId.toString()))
                .anyMatch(e -> "DLQ_JOB_REQUEUED".equals(e.getAction()));
    }

    @Test
    void manualReprocessIncrementsGenerationAndWorkerHeartbeatPersistsCounters() throws Exception {
        UUID callId = ingestCall("ext-reproc-" + UUID.randomUUID());
        outboxRelayService.relayPendingBatch();
        worker.pollAndProcessOnce();
        assertThat(callRepository.findById(callId).orElseThrow().getStatus()).isEqualTo(CallStatus.COMPLETED);

        String auditorToken = login("auditor@voiceguard.test", "auditor-test-password");
        String reviewerToken = login("reviewer@voiceguard.test", "reviewer-test-password");

        mockMvc.perform(post("/api/v1/calls/" + callId + "/reprocess")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/calls/" + callId + "/reprocess")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.complianceOutcome").value("PENDING"))
                .andExpect(jsonPath("$.processingGeneration").value(2));

        outboxRelayService.relayPendingBatch();
        worker.pollAndProcessOnce();

        AuditCallEntity reprocessed = callRepository.findById(callId).orElseThrow();
        assertThat(reprocessed.getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(reprocessed.getProcessingGeneration()).isEqualTo(2);
        assertThat(testProcessor.getInvocationCount(callId)).isEqualTo(2);

        var hb = heartbeatService.recordHeartbeat(WorkerStatus.ACTIVE);
        assertThat(heartbeatRepository.findById(hb.getWorkerId())).isPresent();
        assertThat(hb.getStatus()).isEqualTo(WorkerStatus.ACTIVE);
        assertThat(hb.getProcessedCount()).isGreaterThan(0);
    }

    private UUID ingestCall(String externalCallId) throws Exception {
        String payload = """
                {
                  "externalCallId": "%s",
                  "agentId": "bfsi-worker-agent",
                  "metadata": {"region": "IN-WEST"},
                  "turns": [
                    {"speaker": "AGENT", "text": "Hello, this call is recorded for quality assurance."}
                  ]
                }
                """.formatted(externalCallId);

        MvcResult res = mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isAccepted())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("callId").asText());
    }

    private String login(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("accessToken").asText();
    }
}

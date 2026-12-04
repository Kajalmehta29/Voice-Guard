package com.voiceguard.integration;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.common.Sha256Util;
import com.voiceguard.common.audit.AuditLogRepository;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallIngestionService;
import com.voiceguard.ingestion.CallTurnRepository;
import com.voiceguard.ingestion.Speaker;
import com.voiceguard.ingestion.dto.IngestCallRequest;
import com.voiceguard.ingestion.dto.IngestCallResponse;
import com.voiceguard.outbox.OutboxEventRepository;
import com.voiceguard.outbox.OutboxEventWriter;
import com.voiceguard.outbox.OutboxStatus;
import com.voiceguard.security.IngestionClientEntity;
import com.voiceguard.security.IngestionClientPrincipal;
import com.voiceguard.security.IngestionClientRepository;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("test")
class CallIngestionIntegrationTest {

    private static final String SEEDED_API_KEY = "vg_test_ingest_api_key_001";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16.8-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AuditCallRepository callRepository;

    @Autowired
    private CallTurnRepository turnRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private IngestionClientRepository clientRepository;

    @Autowired
    private CallIngestionService ingestionService;

    @Test
    void singleCallIngestionPersistsTurnsRedactedTextOutboxEventAndAuditLogWithoutLoggingRawTranscript() throws Exception {
        String sentinelSecret = "SENTINEL_TRANSCRIPT_SECRET_998877";
        Logger rootLogger = (Logger) LoggerFactory.getLogger("com.voiceguard");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        rootLogger.addAppender(appender);

        try {
            String idemKey = "idem-single-" + UUID.randomUUID();
            String extCallId = "ext-single-" + UUID.randomUUID();
            String payload = """
                    {
                      "externalCallId": "%s",
                      "agentId": "bfsi-lending-bot-1",
                      "agentName": "Personal Loan Assistant",
                      "metadata": {"region": "IN-SOUTH", "campaign": "LOAN-OFFER"},
                      "turns": [
                        {"speaker": "AGENT", "text": "Hello, this call is recorded. %s", "timestampMs": 0},
                        {"speaker": "CUSTOMER", "text": "My PAN is ABCDE1234F and OTP is 654321", "timestampMs": 2500}
                      ]
                    }
                    """.formatted(extCallId, sentinelSecret);

            MvcResult res = mockMvc.perform(post("/api/v1/calls")
                            .header("X-API-Key", SEEDED_API_KEY)
                            .header("Idempotency-Key", idemKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isAccepted())
                    .andExpect(header().exists("X-Correlation-Id"))
                    .andExpect(jsonPath("$.status").value("INGESTED"))
                    .andExpect(jsonPath("$.complianceOutcome").value("PENDING"))
                    .andExpect(jsonPath("$.idempotencyStatus").value("CREATED"))
                    .andReturn();

            UUID callId = UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("callId").asText());

            var turns = turnRepository.findByCallIdOrderByTurnIndexAsc(callId);
            assertThat(turns).hasSize(2);
            assertThat(turns.get(1).getRedactedText())
                    .contains("[REDACTED_PAN]", "OTP is [REDACTED_OTP]")
                    .doesNotContain("ABCDE1234F", "654321");

            var outbox = outboxEventRepository.findByAggregateTypeAndAggregateIdOrderByCreatedAtAsc(
                    OutboxEventWriter.AGGREGATE_AUDIT_CALL, callId
            );
            assertThat(outbox).hasSize(1);
            assertThat(outbox.getFirst().getStatus()).isEqualTo(OutboxStatus.PENDING);
            assertThat(outbox.getFirst().getEventType()).isEqualTo(OutboxEventWriter.EVENT_CALL_INGESTED);

            var auditLogs = auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc("AUDIT_CALL", callId.toString());
            assertThat(auditLogs).anyMatch(e -> "CALL_INGESTED".equals(e.getAction()));

            // Verify raw transcript never appeared in any application log
            assertThat(appender.list)
                    .noneMatch(ev -> ev.getFormattedMessage().contains(sentinelSecret)
                            || ev.getFormattedMessage().contains("ABCDE1234F"));
        } finally {
            rootLogger.detachAppender(appender);
        }
    }

    @Test
    void scopedIdempotencyHandlesReplayConflictAndCrossClientIsolation() throws Exception {
        String sharedKey = "idem-scoped-" + UUID.randomUUID();
        String sharedExternalCallId = "ext-scoped-" + UUID.randomUUID();

        String payloadA = """
                {
                  "externalCallId": "%s",
                  "agentId": "bfsi-agent-scoped",
                  "metadata": {"region": "IN-WEST", "campaign": "EMI-REMINDER"},
                  "turns": [
                    {"speaker": "AGENT", "text": "Your EMI reminder for next week.", "timestampMs": 0}
                  ]
                }
                """.formatted(sharedExternalCallId);

        // Equivalent payload with reordered metadata keys
        String payloadAEquivalent = """
                {
                  "externalCallId": "%s",
                  "agentId": "bfsi-agent-scoped",
                  "metadata": {"campaign": "EMI-REMINDER", "region": "IN-WEST"},
                  "turns": [
                    {"speaker": "AGENT", "text": "Your EMI reminder for next week.", "timestampMs": 0}
                  ]
                }
                """.formatted(sharedExternalCallId);

        String payloadDifferent = """
                {
                  "externalCallId": "%s",
                  "agentId": "bfsi-agent-scoped",
                  "turns": [
                    {"speaker": "AGENT", "text": "Your loan approval is 100%% guaranteed!", "timestampMs": 0}
                  ]
                }
                """.formatted(sharedExternalCallId);

        // 1. Initial creation -> 202 CREATED
        MvcResult first = mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadA))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.idempotencyStatus").value("CREATED"))
                .andReturn();
        String firstCallId = objectMapper.readTree(first.getResponse().getContentAsString()).get("callId").asText();

        // 2. Same client + same key + canonical equivalent payload -> 200 REPLAYED, same callId
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadAEquivalent))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.callId").value(firstCallId))
                .andExpect(jsonPath("$.idempotencyStatus").value("REPLAYED"));

        // 3. Same client + same key + different payload -> 409 IDEMPOTENCY_KEY_PAYLOAD_MISMATCH
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadDifferent))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_PAYLOAD_MISMATCH"));

        // 4. Same client + NEW key + same externalCallId + same payload -> 200 DUPLICATE_EXTERNAL_CALL_ID
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-new-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.callId").value(firstCallId))
                .andExpect(jsonPath("$.idempotencyStatus").value("DUPLICATE_EXTERNAL_CALL_ID"));

        // 5. Same client + NEW key + same externalCallId + different payload -> 409 EXTERNAL_CALL_ID_CONFLICT
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-conflict-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadDifferent))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("EXTERNAL_CALL_ID_CONFLICT"));

        // 6. Different tenant/client reusing the EXACT same Idempotency-Key & externalCallId -> 202 CREATED
        String secondClientApiKey = "vg_second_client_" + UUID.randomUUID();
        clientRepository.save(new IngestionClientEntity(
                UUID.randomUUID(),
                "second-gateway-" + UUID.randomUUID(),
                "tenant-other-bank",
                "other-voice-gateway",
                Sha256Util.sha256Hex(secondClientApiKey),
                "Other Bank Gateway",
                true,
                Instant.now()
        ));

        MvcResult otherClientRes = mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", secondClientApiKey)
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadA))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.idempotencyStatus").value("CREATED"))
                .andReturn();
        String otherCallId = objectMapper.readTree(otherClientRes.getResponse().getContentAsString()).get("callId").asText();
        assertThat(otherCallId).isNotEqualTo(firstCallId);
    }

    @Test
    void malformedPayloadsAreRejectedWith422AndNeverMarkedCompliant() throws Exception {
        // Empty turns
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-bad-1-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"externalCallId":"bad-1","agentId":"agent-1","turns":[]}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));

        // Blank turn text
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-bad-2-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "externalCallId":"bad-2",
                                  "agentId":"agent-1",
                                  "turns":[{"speaker":"AGENT","text":"   "}]
                                }
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));

        // Invalid speaker enum
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-bad-3-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "externalCallId":"bad-3",
                                  "agentId":"agent-1",
                                  "turns":[{"speaker":"UNKNOWN_ROLE","text":"Hello"}]
                                }
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_REQUEST_BODY"));

        // Missing Idempotency-Key header
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "externalCallId":"bad-4",
                                  "agentId":"agent-1",
                                  "turns":[{"speaker":"AGENT","text":"Hello"}]
                                }
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errorCode").value("MISSING_REQUIRED_HEADER"));

        // callEndedAt before callStartedAt
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-bad-5-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "externalCallId":"bad-5",
                                  "agentId":"agent-1",
                                  "callStartedAt":"2026-01-10T10:05:00Z",
                                  "callEndedAt":"2026-01-10T10:01:00Z",
                                  "turns":[{"speaker":"AGENT","text":"Hello"}]
                                }
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CALL_TIME_RANGE"));
    }

    @Test
    void bulkIngestionIsolatesInvalidAndConflictingItemsWithoutBlockingValidCalls() throws Exception {
        String key1 = "bulk-k1-" + UUID.randomUUID();
        String call1 = "bulk-c1-" + UUID.randomUUID();

        String bulkJson = """
                {
                  "items": [
                    {
                      "idempotencyKey": "%s",
                      "call": {
                        "externalCallId": "%s",
                        "agentId": "bulk-agent",
                        "turns": [{"speaker": "AGENT", "text": "Hello, this call is recorded."}]
                      }
                    },
                    {
                      "idempotencyKey": "%s",
                      "call": {
                        "externalCallId": "%s",
                        "agentId": "bulk-agent",
                        "turns": [{"speaker": "AGENT", "text": "Hello, this call is recorded."}]
                      }
                    },
                    {
                      "idempotencyKey": "%s",
                      "call": {
                        "externalCallId": "%s",
                        "agentId": "bulk-agent",
                        "turns": [{"speaker": "AGENT", "text": "Different text causes conflict"}]
                      }
                    },
                    {
                      "idempotencyKey": "bulk-invalid",
                      "call": {
                        "externalCallId": "bulk-c-invalid",
                        "agentId": "bulk-agent",
                        "turns": []
                      }
                    }
                  ]
                }
                """.formatted(key1, call1, key1, call1, key1, call1);

        MvcResult res = mockMvc.perform(post("/api/v1/calls/bulk")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bulkJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.created").value(1))
                .andExpect(jsonPath("$.replayed").value(1))
                .andExpect(jsonPath("$.conflicts").value(1))
                .andExpect(jsonPath("$.validationFailed").value(1))
                .andReturn();

        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        assertThat(json.get("results").get(0).get("outcome").asText()).isEqualTo("CREATED");
        assertThat(json.get("results").get(1).get("outcome").asText()).isEqualTo("REPLAYED");
        assertThat(json.get("results").get(2).get("outcome").asText()).isEqualTo("CONFLICT");
        assertThat(json.get("results").get(3).get("outcome").asText()).isEqualTo("VALIDATION_FAILED");
    }

    @Test
    void concurrentDuplicateSubmissionsAcross20ThreadsCreateExactlyOneCallAndOneOutboxEvent() throws Exception {
        IngestionClientEntity clientEntity = clientRepository.findByClientKeyId("test-bfsi-gateway").orElseThrow();
        IngestionClientPrincipal principal = new IngestionClientPrincipal(
                clientEntity.getId(),
                clientEntity.getClientKeyId(),
                clientEntity.getTenantId(),
                clientEntity.getSourceSystem(),
                clientEntity.getName()
        );

        String idemKey = "idem-race-" + UUID.randomUUID();
        String extCallId = "ext-race-" + UUID.randomUUID();
        IngestCallRequest request = new IngestCallRequest(
                extCallId,
                "concurrent-agent-" + UUID.randomUUID(),
                "Concurrent Test Bot",
                "BFSI_COLLECTIONS",
                "v1",
                "VOICE",
                null,
                null,
                Map.of("batch", "concurrency-test"),
                List.of(new IngestCallRequest.TurnInput(Speaker.AGENT, "This call is recorded for quality.", 0L))
        );

        int threads = 20;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        List<Future<IngestCallResponse>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                Callable<IngestCallResponse> task = () -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return ingestionService.ingestSingle(principal, idemKey, request);
                };
                futures.add(executor.submit(task));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<IngestCallResponse> responses = new ArrayList<>();
            for (Future<IngestCallResponse> f : futures) {
                responses.add(f.get(15, TimeUnit.SECONDS));
            }

            long createdCount = responses.stream()
                    .filter(r -> r.idempotencyStatus() == IngestCallResponse.IdempotencyStatus.CREATED)
                    .count();
            long replayedCount = responses.stream()
                    .filter(r -> r.idempotencyStatus() == IngestCallResponse.IdempotencyStatus.REPLAYED)
                    .count();

            assertThat(createdCount).isEqualTo(1);
            assertThat(replayedCount).isEqualTo(threads - 1);

            UUID uniqueCallId = responses.getFirst().callId();
            assertThat(responses).allMatch(r -> r.callId().equals(uniqueCallId));

            assertThat(callRepository.findByIngestionClientIdAndIdempotencyKey(clientEntity.getId(), idemKey)).isPresent();
            var outboxRows = outboxEventRepository.findByAggregateTypeAndAggregateIdOrderByCreatedAtAsc(
                    OutboxEventWriter.AGGREGATE_AUDIT_CALL, uniqueCallId
            );
            assertThat(outboxRows).hasSize(1);
        } finally {
            executor.shutdownNow();
        }
    }
}

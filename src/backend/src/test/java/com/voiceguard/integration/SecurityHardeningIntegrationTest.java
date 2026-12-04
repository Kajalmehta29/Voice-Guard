package com.voiceguard.integration;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.common.audit.AuditLogRepository;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.security.LoginRateLimiter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("test")
class SecurityHardeningIntegrationTest {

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
    private AuditLogRepository auditLogRepository;

    @Autowired
    private LoginRateLimiter loginRateLimiter;

    @BeforeEach
    @AfterEach
    void resetRateLimiter() {
        loginRateLimiter.resetAll();
    }

    @Test
    void rejectsDisallowedMetadataKeysAndNeverEchoesSensitiveValues() throws Exception {
        String sensitivePhone = "+91 9876501234";
        String body = """
                {
                  "externalCallId": "ext-bad-meta-%s",
                  "agentId": "bfsi-agent-sec",
                  "metadata": {
                    "customerPhone": "%s",
                    "customerEmail": "secret@bank.example"
                  },
                  "turns": [{"speaker": "AGENT", "text": "Hello, this call is recorded."}]
                }
                """.formatted(UUID.randomUUID(), sensitivePhone);

        MvcResult res = mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-bad-meta-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errorCode").value("INVALID_METADATA_FIELD"))
                .andReturn();

        assertThat(res.getResponse().getContentAsString())
                .doesNotContain(sensitivePhone, "secret@bank.example");
    }

    @Test
    void rejectsNestedMetadataAndOverlongMetadataValues() throws Exception {
        String nestedBody = """
                {
                  "externalCallId": "ext-nested-%s",
                  "agentId": "bfsi-agent-sec",
                  "metadata": {
                    "region": {"deep": "nested"}
                  },
                  "turns": [{"speaker": "AGENT", "text": "Hello."}]
                }
                """.formatted(UUID.randomUUID());

        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-nested-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(nestedBody))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errorCode").value("INVALID_METADATA_DEPTH"));

        String longValueBody = """
                {
                  "externalCallId": "ext-long-%s",
                  "agentId": "bfsi-agent-sec",
                  "metadata": {
                    "campaign": "%s"
                  },
                  "turns": [{"speaker": "AGENT", "text": "Hello."}]
                }
                """.formatted(UUID.randomUUID(), "A".repeat(150));

        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-long-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(longValueBody))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errorCode").value("METADATA_VALUE_TOO_LONG"));
    }

    @Test
    void redactsPiiInPermittedMetadataBeforeStorageRestrictsAuditorViewAndProtectsLogsAndAuditLogs() throws Exception {
        Logger appLogger = (Logger) LoggerFactory.getLogger("com.voiceguard");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        appLogger.addAppender(appender);

        try {
            String phone = "9876543210";
            String email = "borrower.pii@example.com";
            String pan = "ABCDE1234F";
            String account = "123456789012";
            String rawSentinel = "RAW_TURN_SECRET_XYZ_7744";

            String body = """
                    {
                      "externalCallId": "ext-meta-pii-%s",
                      "agentId": "bfsi-agent-sec",
                      "metadata": {
                        "region": "IN-WEST %s",
                        "campaign": "EMI %s PAN %s",
                        "callDisposition": "Account number %s",
                        "tags": ["collections", "callback %s"]
                      },
                      "turns": [
                        {"speaker": "CUSTOMER", "text": "Hello %s my PAN is %s"}
                      ]
                    }
                    """.formatted(UUID.randomUUID(), phone, email, pan, account, phone, rawSentinel, pan);

            MvcResult ingestRes = mockMvc.perform(post("/api/v1/calls")
                            .header("X-API-Key", SEEDED_API_KEY)
                            .header("Idempotency-Key", "idem-meta-pii-" + UUID.randomUUID())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isAccepted())
                    .andReturn();

            UUID callId = UUID.fromString(objectMapper.readTree(ingestRes.getResponse().getContentAsString()).get("callId").asText());

            // 1. Verify PostgreSQL stored ONLY redacted metadata
            var persisted = callRepository.findById(callId).orElseThrow();
            String persistedMetaJson = objectMapper.writeValueAsString(persisted.getMetadataJson());
            assertThat(persistedMetaJson)
                    .doesNotContain(phone, email, pan, account)
                    .contains("[REDACTED_PHONE]", "[REDACTED_EMAIL]", "[REDACTED_PAN]", "[REDACTED_ACCOUNT]");

            // 2. AUDITOR sees only redacted safe routing keys; restricted operational fields omitted
            String auditorToken = loginAndGetToken("auditor@voiceguard.test", "auditor-test-password");
            mockMvc.perform(get("/api/v1/calls/" + callId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.metadata.region").value("IN-WEST [REDACTED_PHONE]"))
                    .andExpect(jsonPath("$.metadata.campaign").doesNotExist())
                    .andExpect(jsonPath("$.metadata.callDisposition").doesNotExist())
                    .andExpect(jsonPath("$.metadata.tags").doesNotExist());

            // 3. REVIEWER sees redacted operational metadata AND can request includeRaw=true (audited)
            String reviewerToken = loginAndGetToken("reviewer@voiceguard.test", "reviewer-test-password");
            MvcResult reviewerRes = mockMvc.perform(get("/api/v1/calls/" + callId + "?includeRaw=true")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.metadata.region").value("IN-WEST [REDACTED_PHONE]"))
                    .andExpect(jsonPath("$.metadata.campaign").value("EMI [REDACTED_EMAIL] PAN [REDACTED_PAN]"))
                    .andExpect(jsonPath("$.metadata.callDisposition").value("Account number [REDACTED_ACCOUNT]"))
                    .andExpect(jsonPath("$.turns[0].rawText").value("Hello " + rawSentinel + " my PAN is " + pan))
                    .andReturn();

            // Even REVIEWER never receives unredacted PII in metadata
            JsonNode reviewerMeta = objectMapper.readTree(reviewerRes.getResponse().getContentAsString()).get("metadata");
            assertThat(reviewerMeta.toString()).doesNotContain(phone, email, pan, account);

            // 4. Verify audit_logs preserve RAW_TRANSCRIPT_ACCESSED and never contain raw transcript or PII
            var auditEntries = auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc("AUDIT_CALL", callId.toString());
            assertThat(auditEntries).anyMatch(e -> "RAW_TRANSCRIPT_ACCESSED".equals(e.getAction()));
            String serializedAuditLogs = objectMapper.writeValueAsString(auditEntries);
            assertThat(serializedAuditLogs).doesNotContain(rawSentinel, phone, email, pan, account);

            // 5. Verify application logs never leaked raw transcript or sensitive metadata values
            assertThat(appender.list).noneMatch(ev -> {
                String msg = ev.getFormattedMessage();
                return msg.contains(rawSentinel) || msg.contains(phone) || msg.contains(email)
                        || msg.contains(pan) || msg.contains(account);
            });
        } finally {
            appLogger.detachAppender(appender);
        }
    }

    @Test
    void rejectsOversizedSingleAndBulkRequestsWith413Rfc7807() throws Exception {
        // Single call > 512 KB (524,288 bytes) with Content-Length
        byte[] oversizedSingle = ("{\"externalCallId\":\"big\",\"agentId\":\"a\",\"turns\":[{\"speaker\":\"AGENT\",\"text\":\""
                + "x".repeat(530_000) + "\"}]}").getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-big-single")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversizedSingle))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.errorCode").value("PAYLOAD_TOO_LARGE"))
                .andExpect(jsonPath("$.status").value(413));

        // Oversized streaming request WITHOUT Content-Length header (chunked bypass attempt)
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-big-chunked")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversizedSingle)
                        .with(req -> {
                            req.addHeader("Transfer-Encoding", "chunked");
                            return req;
                        }))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.errorCode").value("PAYLOAD_TOO_LARGE"));

        // Bulk request > 4 MB (4,194,304 bytes)
        byte[] oversizedBulk = ("{\"items\":[{\"idempotencyKey\":\"k1\",\"call\":{\"externalCallId\":\"b\",\"agentId\":\"a\",\"turns\":[{\"speaker\":\"AGENT\",\"text\":\""
                + "y".repeat(4_250_000) + "\"}]}}]}").getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/api/v1/calls/bulk")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversizedBulk))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.errorCode").value("PAYLOAD_TOO_LARGE"))
                .andExpect(jsonPath("$.status").value(413));
    }

    @Test
    void loginThrottlingReturnsGeneric401AndThen429WithRetryAfterForBothKnownAndUnknownUsers() throws Exception {
        // 1. Repeated failed attempts against existing user
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/v1/auth/login")
                            .with(req -> {
                                req.setRemoteAddr("192.0.2.10");
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"username":"admin@voiceguard.test","password":"wrong-password"}
                                    """))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"))
                    .andExpect(jsonPath("$.detail").value("Invalid username or password"));
        }

        // 6th attempt -> 429 Too Many Requests with Retry-After header
        mockMvc.perform(post("/api/v1/auth/login")
                        .with(req -> {
                            req.setRemoteAddr("192.0.2.10");
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"admin@voiceguard.test","password":"admin-test-password"}
                                """))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.errorCode").value("LOGIN_RATE_LIMITED"));

        // 2. Repeated failed attempts against non-existent user from another IP produce identical generic error & throttle
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/v1/auth/login")
                            .with(req -> {
                                req.setRemoteAddr("192.0.2.20");
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"username":"nonexistent@voiceguard.test","password":"any-password"}
                                    """))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"))
                    .andExpect(jsonPath("$.detail").value("Invalid username or password"));
        }

        mockMvc.perform(post("/api/v1/auth/login")
                        .with(req -> {
                            req.setRemoteAddr("192.0.2.20");
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"nonexistent@voiceguard.test","password":"any-password"}
                                """))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.errorCode").value("LOGIN_RATE_LIMITED"));
    }

    @Test
    void concurrentParallelLoginHttpRequestsCannotBypassMaxAttemptsLimit() throws Exception {
        int threads = 12;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);

        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                                    .with(req -> {
                                        req.setRemoteAddr("192.0.2.55");
                                        return req;
                                    })
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("""
                                            {"username":"admin@voiceguard.test","password":"wrong-parallel-password"}
                                            """))
                            .andReturn();
                    return res.getResponse().getStatus();
                }));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int unauthorizedCount = 0;
            int rateLimitedCount = 0;
            for (Future<Integer> f : futures) {
                int code = f.get(15, TimeUnit.SECONDS);
                if (code == 401) {
                    unauthorizedCount++;
                } else if (code == 429) {
                    rateLimitedCount++;
                }
            }

            assertThat(unauthorizedCount).isEqualTo(5);
            assertThat(rateLimitedCount).isEqualTo(threads - 5);
        } finally {
            executor.shutdownNow();
        }
    }

    private String loginAndGetToken(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .with(req -> {
                            req.setRemoteAddr("192.0.2.99");
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
    }
}

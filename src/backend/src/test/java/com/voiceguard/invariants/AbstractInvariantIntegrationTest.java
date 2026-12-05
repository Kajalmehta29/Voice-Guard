package com.voiceguard.invariants;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.common.audit.AuditLogRepository;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallTurnRepository;
import com.voiceguard.outbox.OutboxEventRepository;
import com.voiceguard.outbox.OutboxRelayService;
import com.voiceguard.policy.aggregator.AuditExecutionRepository;
import com.voiceguard.policy.aggregator.ViolationRepository;
import com.voiceguard.policy.ai.LlmEvaluatorPort;
import com.voiceguard.policy.registry.PolicyRepository;
import com.voiceguard.policy.registry.PolicyVersionRepository;
import com.voiceguard.policy.validation.AiOutputValidator;
import com.voiceguard.policy.validation.EvidenceValidator;
import com.voiceguard.security.IngestionClientRepository;
import com.voiceguard.worker.CallProcessingWorker;
import com.voiceguard.worker.DeadLetterJobRepository;
import com.voiceguard.worker.RedisStreamGateway;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Shared Testcontainers singleton harness for all 10 dedicated system-invariant verification suites
 * and the held-out BFSI accuracy evaluation suite. Uses a single cached Spring Boot context backed
 * by real PostgreSQL 16.8 and Redis 7.4.2 containers.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractInvariantIntegrationTest {

    protected static final String SEEDED_API_KEY = "vg_test_ingest_api_key_001";

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16.8-alpine");
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4.2-alpine")
            .withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void registerContainerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected OutboxRelayService outboxRelayService;

    @Autowired
    protected OutboxEventRepository outboxEventRepository;

    @Autowired
    protected CallProcessingWorker worker;

    @Autowired
    protected AuditCallRepository callRepository;

    @Autowired
    protected CallTurnRepository turnRepository;

    @Autowired
    protected AuditExecutionRepository executionRepository;

    @Autowired
    protected ViolationRepository violationRepository;

    @Autowired
    protected PolicyRepository policyRepository;

    @Autowired
    protected PolicyVersionRepository policyVersionRepository;

    @Autowired
    protected DeadLetterJobRepository deadLetterJobRepository;

    @Autowired
    protected AuditLogRepository auditLogRepository;

    @Autowired
    protected IngestionClientRepository ingestionClientRepository;

    @Autowired
    protected EvidenceValidator evidenceValidator;

    @Autowired
    protected AiOutputValidator aiOutputValidator;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    protected LlmEvaluatorPort llmEvaluator;

    @MockitoSpyBean
    protected RedisStreamGateway redisStreamGateway;

    @BeforeEach
    void resetSharedSpies() {
        reset(llmEvaluator, redisStreamGateway);
    }

    protected UUID ingestCall(String externalCallId, String agentId, List<Map<String, Object>> turns) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "externalCallId", externalCallId,
                "agentId", agentId,
                "agentName", "Invariant Agent " + agentId,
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

    protected void relayAndDrainAll() {
        int guard = 0;
        while (guard++ < 25) {
            int relayed = outboxRelayService.relayPendingBatch();
            int processed = worker.pollAndProcessOnce();
            if (relayed == 0 && processed == 0) {
                break;
            }
        }
    }

    protected String loginAndGetToken(String username, String password) throws Exception {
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

    protected Path resolveRepoRoot() {
        Path cwd = Path.of("").toAbsolutePath();
        if (Files.exists(cwd.resolve("datasets"))) {
            return cwd;
        }
        if (cwd.getParent() != null && cwd.getParent().getParent() != null
                && Files.exists(cwd.getParent().getParent().resolve("datasets"))) {
            return cwd.getParent().getParent();
        }
        throw new IllegalStateException("Cannot locate repository root containing datasets/ from " + cwd);
    }
}

package com.voiceguard.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.common.audit.AuditLogRepository;
import org.junit.jupiter.api.Test;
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

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("test")
class AuthAndRbacIntegrationTest {

    private static final String SEEDED_API_KEY = "vg_test_ingest_api_key_001";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16.8-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Test
    void seededUsersAuthenticateViaJwtAndInvalidCredentialsReturn401ProblemDetail() throws Exception {
        String adminToken = loginAndGetToken("admin@voiceguard.test", "admin-test-password", "ADMIN");
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("admin@voiceguard.test"))
                .andExpect(jsonPath("$.role").value("ADMIN"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"admin@voiceguard.test","password":"wrong-password"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"));

        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void ingestionEndpointRequiresApiKeyAndRejectsDashboardJwt() throws Exception {
        String adminToken = loginAndGetToken("admin@voiceguard.test", "admin-test-password", "ADMIN");
        String body = sampleCallJson("ext-rbac-" + UUID.randomUUID());

        // Missing credentials -> 401
        mockMvc.perform(post("/api/v1/calls")
                        .header("Idempotency-Key", "idem-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        // Dashboard JWT on ingestion endpoint -> 403
        mockMvc.perform(post("/api/v1/calls")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .header("Idempotency-Key", "idem-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }

    @Test
    void rawTranscriptAccessEnforcesRbacAndRecordsAuditLog() throws Exception {
        String callId = ingestSampleCall("ext-raw-rbac-" + UUID.randomUUID());
        String auditorToken = loginAndGetToken("auditor@voiceguard.test", "auditor-test-password", "AUDITOR");
        String reviewerToken = loginAndGetToken("reviewer@voiceguard.test", "reviewer-test-password", "REVIEWER");

        // Auditor default view gets redactedText only, rawText is null
        mockMvc.perform(get("/api/v1/calls/" + callId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rawIncluded").value(false))
                .andExpect(jsonPath("$.turns[0].redactedText").value("Please verify PAN [REDACTED_PAN]"))
                .andExpect(jsonPath("$.turns[0].rawText").doesNotExist());

        // Auditor requesting includeRaw=true is denied 403
        mockMvc.perform(get("/api/v1/calls/" + callId + "?includeRaw=true")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("RAW_TRANSCRIPT_FORBIDDEN"));

        // Reviewer requesting includeRaw=true succeeds and writes RAW_TRANSCRIPT_ACCESSED audit log
        mockMvc.perform(get("/api/v1/calls/" + callId + "?includeRaw=true")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rawIncluded").value(true))
                .andExpect(jsonPath("$.turns[0].rawText").value("Please verify PAN ABCDE1234F"));

        var logs = auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc("AUDIT_CALL", callId);
        assertThat(logs).anySatisfy(entry -> {
            assertThat(entry.getAction()).isEqualTo("RAW_TRANSCRIPT_ACCESSED");
            assertThat(entry.getActorId()).isEqualTo("reviewer@voiceguard.test");
            assertThat(entry.getActorRole()).isEqualTo("REVIEWER");
        });
    }

    private String loginAndGetToken(String username, String password, String expectedRole) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value(expectedRole))
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("accessToken").asText();
    }

    private String ingestSampleCall(String externalCallId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "idem-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sampleCallJson(externalCallId)))
                .andExpect(status().isAccepted())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("callId").asText();
    }

    private String sampleCallJson(String externalCallId) {
        return """
                {
                  "externalCallId": "%s",
                  "agentId": "bfsi-agent-01",
                  "agentName": "Loan Assist Bot",
                  "turns": [
                    { "speaker": "CUSTOMER", "text": "Please verify PAN ABCDE1234F", "timestampMs": 1000 }
                  ]
                }
                """.formatted(externalCallId);
    }
}

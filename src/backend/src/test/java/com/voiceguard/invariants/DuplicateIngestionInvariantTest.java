package com.voiceguard.invariants;

import com.voiceguard.common.Sha256Util;
import com.voiceguard.security.IngestionClientEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Invariant 1: Duplicate submissions cannot create duplicate audit records
 * (scoped per client/tenant/source, including 20-thread concurrent race).
 */
class DuplicateIngestionInvariantTest extends AbstractInvariantIntegrationTest {

    @Test
    void scopedIdempotencyAndExternalCallConflictSemanticsHold() throws Exception {
        String extId = "inv1-scoped-" + UUID.randomUUID();
        String idemKey = "inv1-key-" + UUID.randomUUID();
        String payload = objectMapper.writeValueAsString(Map.of(
                "externalCallId", extId,
                "agentId", "inv1-agent",
                "turns", List.of(Map.of("speaker", "AGENT", "text", "This call is recorded for compliance.", "timestampMs", 0))
        ));

        // 1. First submission -> 202 CREATED
        MvcResult first = mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.idempotencyStatus").value("CREATED"))
                .andReturn();
        String callId = objectMapper.readTree(first.getResponse().getContentAsString()).get("callId").asText();

        // 2. Exact replay -> 200 REPLAYED returning same callId
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.idempotencyStatus").value("REPLAYED"))
                .andExpect(jsonPath("$.callId").value(callId));

        // 3. Same key + mutated payload -> 409 IDEMPOTENCY_KEY_PAYLOAD_MISMATCH
        String mutatedPayload = objectMapper.writeValueAsString(Map.of(
                "externalCallId", extId,
                "agentId", "inv1-agent",
                "turns", List.of(Map.of("speaker", "AGENT", "text", "Different transcript body.", "timestampMs", 0))
        ));
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mutatedPayload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_PAYLOAD_MISMATCH"));

        // 4. New key + same externalCallId + same payload -> 200 DUPLICATE_EXTERNAL_CALL_ID
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "inv1-other-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.idempotencyStatus").value("DUPLICATE_EXTERNAL_CALL_ID"))
                .andExpect(jsonPath("$.callId").value(callId));

        // 5. New key + same externalCallId + different payload -> 409 EXTERNAL_CALL_ID_CONFLICT
        mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", SEEDED_API_KEY)
                        .header("Idempotency-Key", "inv1-conflict-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mutatedPayload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("EXTERNAL_CALL_ID_CONFLICT"));

        // 6. Different ingestion client using the SAME idempotency key is isolated independently -> 202 CREATED
        String secondApiKey = "vg_test_second_client_" + UUID.randomUUID();
        ingestionClientRepository.saveAndFlush(new IngestionClientEntity(
                UUID.randomUUID(),
                "client-b-" + UUID.randomUUID().toString().substring(0, 8),
                "tenant-isolated-b",
                "voice-gateway-b",
                Sha256Util.sha256Hex(secondApiKey),
                "Isolated Tenant B Gateway",
                true,
                Instant.now()
        ));

        MvcResult otherClientRes = mockMvc.perform(post("/api/v1/calls")
                        .header("X-API-Key", secondApiKey)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.idempotencyStatus").value("CREATED"))
                .andReturn();
        String otherCallId = objectMapper.readTree(otherClientRes.getResponse().getContentAsString()).get("callId").asText();
        assertThat(otherCallId).isNotEqualTo(callId);
    }

    @Test
    void twentyConcurrentDuplicateSubmissionsCreateStrictlyOneAuditCallRecord() throws Exception {
        String extId = "inv1-race-" + UUID.randomUUID();
        String idemKey = "inv1-race-key-" + UUID.randomUUID();
        String payload = objectMapper.writeValueAsString(Map.of(
                "externalCallId", extId,
                "agentId", "inv1-race-agent",
                "turns", List.of(Map.of("speaker", "AGENT", "text", "Hello, this call is recorded for compliance.", "timestampMs", 0))
        ));

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/calls")
                                .header("X-API-Key", SEEDED_API_KEY)
                                .header("Idempotency-Key", idemKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn();
            }));
        }

        ready.await();
        start.countDown();

        int createdCount = 0;
        int replayedCount = 0;
        Set<String> returnedCallIds = new HashSet<>();

        for (Future<MvcResult> f : futures) {
            MvcResult res = f.get();
            int code = res.getResponse().getStatus();
            assertThat(code).isIn(200, 202);
            var json = objectMapper.readTree(res.getResponse().getContentAsString());
            returnedCallIds.add(json.get("callId").asText());
            if (code == 202) {
                createdCount++;
            } else {
                replayedCount++;
            }
        }
        pool.shutdownNow();

        assertThat(createdCount).isEqualTo(1);
        assertThat(replayedCount).isEqualTo(threads - 1);
        assertThat(returnedCallIds).hasSize(1);

        Integer rowCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_calls WHERE external_call_id = ?",
                Integer.class,
                extId
        );
        assertThat(rowCount).isEqualTo(1);
    }
}

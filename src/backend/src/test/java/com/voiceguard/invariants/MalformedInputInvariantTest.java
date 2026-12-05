package com.voiceguard.invariants;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Invariant 5: Missing or malformed inputs cannot be marked compliant — verified across all
 * synthetic malformed dataset cases (HTTP 422) and DB-level chk_compliant_requires_completed.
 */
class MalformedInputInvariantTest extends AbstractInvariantIntegrationTest {

    @Test
    void allMalformedDatasetPayloadsAreRejectedWith422AndDbBlocksNonCompletedCompliant() throws Exception {
        Path malformedPath = resolveRepoRoot().resolve("datasets/dev/malformed-payloads.json");
        JsonNode cases = objectMapper.readTree(Files.readString(malformedPath));
        assertThat(cases.isArray()).isTrue();
        assertThat(cases.size()).isGreaterThanOrEqualTo(7);

        for (JsonNode testCase : cases) {
            String caseName = testCase.get("caseName").asText();
            String payloadJson = objectMapper.writeValueAsString(testCase.get("payload"));

            mockMvc.perform(post("/api/v1/calls")
                            .header("X-API-Key", SEEDED_API_KEY)
                            .header("Idempotency-Key", "inv5-" + caseName + "-" + UUID.randomUUID())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payloadJson))
                    .andExpect(status().isUnprocessableEntity());
        }

        // Verify DB constraint forbids marking a non-COMPLETED call COMPLIANT
        UUID ingestedCallId = ingestCall("inv5-db-check-" + UUID.randomUUID(), "inv5-agent", List.of(
                Map.of("speaker", "AGENT", "text", "Hello, this call is recorded.", "timestampMs", 0)
        ));

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE audit_calls SET compliance_outcome = 'COMPLIANT' WHERE id = ?", ingestedCallId))
                .isInstanceOf(DataAccessException.class)
                .rootCause()
                .hasMessageContaining("chk_compliant_requires_completed");
    }
}

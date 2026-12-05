package com.voiceguard.invariants;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Invariant 8: Audit history cannot be silently overwritten — PostgreSQL append-only triggers
 * reject direct SQL UPDATE and DELETE on audit_logs, violation_reviews, and policy_versions.
 */
class AuditImmutabilityInvariantTest extends AbstractInvariantIntegrationTest {

    @Test
    void appendOnlyTriggersBlockUpdateAndDeleteOnAuditLogsViolationReviewsAndPolicyVersions() throws Exception {
        UUID callId = ingestCall("inv8-immutability-" + UUID.randomUUID(), "inv8-agent", List.of(
                Map.of("speaker", "AGENT", "text", "This call is recorded. Your approval is 100% guaranteed.", "timestampMs", 0)
        ));
        relayAndDrainAll();

        var violations = violationRepository.findByCallIdOrderByCreatedAtAsc(callId);
        assertThat(violations).hasSize(1);
        UUID violationId = violations.getFirst().getId();
        UUID policyVersionId = violations.getFirst().getPolicyVersionId();

        String reviewerToken = loginAndGetToken("reviewer@voiceguard.test", "reviewer-test-password");
        var res = mockMvc.perform(post("/api/v1/violations/{id}/reviews", violationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newStatus\":\"CONFIRMED\",\"resolutionNote\":\"Verified critical breach\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID reviewId = UUID.fromString(
                objectMapper.readTree(res.getResponse().getContentAsString())
                        .get("reviews").get(0).get("reviewId").asText()
        );

        Long auditLogId = jdbcTemplate.queryForObject("SELECT id FROM audit_logs ORDER BY id DESC LIMIT 1", Long.class);
        assertThat(auditLogId).isNotNull();

        // 1. audit_logs
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE audit_logs SET action = 'TAMPERED' WHERE id = ?", auditLogId))
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM audit_logs WHERE id = ?", auditLogId))
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");

        // 2. violation_reviews
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE violation_reviews SET resolution_note = 'TAMPERED' WHERE id = ?", reviewId))
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM violation_reviews WHERE id = ?", reviewId))
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");

        // 3. policy_versions
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE policy_versions SET name = 'TAMPERED' WHERE id = ?", policyVersionId))
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM policy_versions WHERE id = ?", policyVersionId))
                .isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");
    }
}

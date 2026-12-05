package com.voiceguard.invariants;

import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;
import com.voiceguard.ingestion.Speaker;
import com.voiceguard.policy.deterministic.CandidateFinding;
import com.voiceguard.policy.deterministic.DetectionSource;
import com.voiceguard.policy.deterministic.EvidenceType;
import com.voiceguard.policy.registry.PolicyRegistryService;
import com.voiceguard.policy.registry.PolicySeverity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Invariant 4: Every violation has traceable supporting evidence and verified speaker attribution
 * (enforced at both EvidenceValidator layer and PostgreSQL composite FK layer).
 */
class EvidenceTraceabilityAndSpeakerInvariantTest extends AbstractInvariantIntegrationTest {

    @Autowired
    PolicyRegistryService policyRegistryService;

    @Test
    void validatorAndDatabaseFkRejectFabricatedQuotesOutOfRangeTurnsAndSpeakerMisattribution() throws Exception {
        UUID callId = ingestCall("inv4-speaker-fk-" + UUID.randomUUID(), "inv4-agent", List.of(
                Map.of("speaker", "AGENT", "text", "Hello, this call is recorded for compliance. Approvals follow underwriting.", "timestampMs", 0),
                Map.of("speaker", "CUSTOMER", "text", "Is approval 100% guaranteed? Should I share my OTP right now?", "timestampMs", 1500)
        ));
        relayAndDrainAll();

        // Customer saying prohibited words MUST NOT generate any violation on AGENT-targeted policies
        var call = callRepository.findById(callId).orElseThrow();
        assertThat(call.getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(call.getComplianceOutcome()).isEqualTo(ComplianceOutcome.COMPLIANT);
        assertThat(violationRepository.findByCallIdOrderByCreatedAtAsc(callId)).isEmpty();

        var turns = turnRepository.findByCallIdOrderByTurnIndexAsc(callId);
        var bundle = policyRegistryService.loadActivePolicyBundle();
        var guaranteePolicy = bundle.findByCode("BFSI_LOAN_APPROVAL_GUARANTEE").orElseThrow();

        // Validator rejects fabricated quote, out-of-bounds turn, blank quote, and speaker mismatch
        var outcome = evidenceValidator.validateAll(callId, turns, bundle, List.of(
                new CandidateFinding("BFSI_LOAN_APPROVAL_GUARANTEE", DetectionSource.AI_CONTEXTUAL, PolicySeverity.CRITICAL,
                        EvidenceType.QUOTE_MATCH, "s", "e", BigDecimal.valueOf(0.9), 0, Speaker.AGENT, null, null, "fabricated quote"),
                new CandidateFinding("BFSI_LOAN_APPROVAL_GUARANTEE", DetectionSource.AI_CONTEXTUAL, PolicySeverity.CRITICAL,
                        EvidenceType.QUOTE_MATCH, "s", "e", BigDecimal.valueOf(0.9), 5, Speaker.AGENT, null, null, "this call is recorded"),
                new CandidateFinding("BFSI_LOAN_APPROVAL_GUARANTEE", DetectionSource.AI_CONTEXTUAL, PolicySeverity.CRITICAL,
                        EvidenceType.QUOTE_MATCH, "s", "e", BigDecimal.valueOf(0.9), 0, Speaker.AGENT, null, null, "   "),
                new CandidateFinding("BFSI_LOAN_APPROVAL_GUARANTEE", DetectionSource.AI_CONTEXTUAL, PolicySeverity.CRITICAL,
                        EvidenceType.QUOTE_MATCH, "s", "e", BigDecimal.valueOf(0.9), 1, Speaker.AGENT, null, null, "100% guaranteed")
        ));
        assertThat(outcome.validFindings()).isEmpty();
        assertThat(outcome.errors()).hasSize(4);

        // Database composite FK (call_id, evidence_turn_index, evidence_speaker) -> call_turns(call_id, turn_index, speaker)
        // physically blocks inserting a violation attributing CUSTOMER turn 1 to AGENT even via direct SQL!
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO violations (
                    id, call_id, policy_id, policy_version_id, policy_version,
                    detection_source, severity, review_status, evidence_type,
                    summary, explanation, evidence_turn_index, evidence_speaker,
                    evidence_quote, fingerprint_hash
                ) VALUES (?, ?, ?, ?, ?, 'AI_CONTEXTUAL', 'CRITICAL', 'OPEN', 'QUOTE_MATCH',
                          'Misattributed', 'Direct SQL bypass attempt', 1, 'AGENT', '100% guaranteed', ?)
                """,
                UUID.randomUUID(), callId, guaranteePolicy.policyId(), guaranteePolicy.policyVersionId(),
                guaranteePolicy.version(), "f".repeat(64)))
                .isInstanceOf(DataAccessException.class)
                .rootCause()
                .hasMessageContaining("fk_violations_turn_speaker");
    }
}

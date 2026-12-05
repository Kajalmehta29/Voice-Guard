package com.voiceguard.policy.deterministic;

import com.voiceguard.ingestion.Speaker;
import com.voiceguard.policy.registry.PolicySeverity;

import java.math.BigDecimal;

/**
 * Unvalidated finding candidate emitted by either the deterministic engine or an LLM adapter.
 * Every candidate MUST pass {@link com.voiceguard.policy.validation.EvidenceValidator} before persistence.
 */
public record CandidateFinding(
        String policyCode,
        DetectionSource detectionSource,
        PolicySeverity severity,
        EvidenceType evidenceType,
        String summary,
        String explanation,
        BigDecimal rawModelScore,
        int evidenceTurnIndex,
        Speaker evidenceSpeaker,
        Integer evidenceStartOffset,
        Integer evidenceEndOffset,
        String evidenceQuote
) {
}

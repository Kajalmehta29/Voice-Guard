package com.voiceguard.policy.validation;

import com.voiceguard.ingestion.Speaker;
import com.voiceguard.policy.deterministic.DetectionSource;
import com.voiceguard.policy.deterministic.EvidenceType;
import com.voiceguard.policy.registry.PolicySeverity;

import java.math.BigDecimal;
import java.util.UUID;

public record ValidatedFinding(
        UUID callId,
        UUID policyId,
        UUID policyVersionId,
        String policyCode,
        int policyVersion,
        DetectionSource detectionSource,
        PolicySeverity severity,
        EvidenceType evidenceType,
        String summary,
        String explanation,
        BigDecimal rawModelScore,
        int evidenceTurnIndex,
        Speaker evidenceSpeaker,
        int evidenceStartOffset,
        int evidenceEndOffset,
        String evidenceQuote,
        String fingerprintHash
) {
}

package com.voiceguard.worker;

import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.ComplianceOutcome;

/**
 * Safe Phase 3 fallback processor used until Phase 4 plugs in the deterministic + AI policy engine.
 * Routes calls to NEEDS_HUMAN_REVIEW (INDETERMINATE) rather than ever defaulting to COMPLIANT.
 */
public class BaselinePhase3CallProcessor implements CallAuditProcessor {

    @Override
    public ProcessingResult process(AuditCallEntity call, int attemptNumber) {
        return ProcessingResult.needsHumanReview(
                ComplianceOutcome.INDETERMINATE,
                "POLICY_ENGINE_NOT_CONFIGURED",
                "Policy engine evaluation pending Phase 4 integration"
        );
    }
}

package com.voiceguard.worker;

import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.ComplianceOutcome;

/**
 * Extension port invoked by {@link CallProcessingWorker} to evaluate a claimed call.
 * Phase 4 provides the full BFSI deterministic + LLM policy engine implementation.
 */
public interface CallAuditProcessor {

    ProcessingResult process(AuditCallEntity call, int attemptNumber);

    record ProcessingResult(
            ResultDisposition disposition,
            ComplianceOutcome complianceOutcome,
            String errorCode,
            String errorMessage
    ) {
        public static ProcessingResult completed(ComplianceOutcome outcome) {
            if (outcome != ComplianceOutcome.COMPLIANT && outcome != ComplianceOutcome.NON_COMPLIANT) {
                throw new IllegalArgumentException("Completed disposition requires COMPLIANT or NON_COMPLIANT");
            }
            return new ProcessingResult(ResultDisposition.COMPLETED, outcome, null, null);
        }

        public static ProcessingResult needsHumanReview(ComplianceOutcome outcome, String errorCode, String errorMessage) {
            if (outcome == ComplianceOutcome.COMPLIANT) {
                throw new IllegalArgumentException("NEEDS_HUMAN_REVIEW cannot carry COMPLIANT outcome");
            }
            return new ProcessingResult(ResultDisposition.NEEDS_HUMAN_REVIEW, outcome, errorCode, errorMessage);
        }
    }

    enum ResultDisposition {
        COMPLETED,
        NEEDS_HUMAN_REVIEW
    }
}

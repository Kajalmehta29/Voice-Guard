package com.voiceguard.worker;

import com.voiceguard.policy.redaction.PiiRedactor;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;

/**
 * Produces strictly safe, sanitized operational error codes and failure descriptions for
 * persistence in audit_calls, dead_letter_jobs, and Redis DLQ entries.
 *
 * <p>Raw exception messages are NEVER persisted because downstream HTTP/parser/DB errors
 * may embed phone numbers, account numbers, OTPs, PANs, or transcript excerpts.
 */
@Component
public class SafeFailureReasonSanitizer {

    private static final Map<String, String> SAFE_DESCRIPTIONS = Map.ofEntries(
            Map.entry("PROVIDER_TIMEOUT", "External evaluation provider timed out before completing"),
            Map.entry("PROVIDER_RATE_LIMITED", "External evaluation provider rate limit exceeded"),
            Map.entry("PROVIDER_UNAVAILABLE", "External evaluation provider was temporarily unavailable"),
            Map.entry("PROVIDER_CONFIG_MISSING", "External evaluation provider credentials or configuration are missing"),
            Map.entry("PROVIDER_CLIENT_ERROR", "External evaluation provider rejected the evaluation request"),
            Map.entry("AI_EVALUATION_FAILED", "AI contextual evaluation failed and call was routed for human review"),
            Map.entry("MALFORMED_AI_OUTPUT", "AI evaluator output failed strict schema or evidence validation"),
            Map.entry("EMPTY_TRANSCRIPT", "Call transcript contained no turns for policy evaluation"),
            Map.entry("NO_AGENT_TURNS_FOR_OMISSION_CHECK", "Call contained no agent turns to verify mandatory opening disclosures"),
            Map.entry("HUMAN_REVIEW_REQUIRED", "Call requires manual compliance review"),
            Map.entry("POLICY_ENGINE_NOT_CONFIGURED", "Policy engine evaluation pending Phase 4 integration"),
            Map.entry("WORKER_CRASH_RECOVERED", "Reclaimed stale pending message after worker crash"),
            Map.entry("WORKER_CRASH_EXHAUSTED", "Worker failed repeatedly before committing audit execution"),
            Map.entry("TRANSIENT_FAILURE_EXHAUSTED", "Transient processing failure exhausted maximum retry attempts"),
            Map.entry("NON_RETRYABLE_ERROR", "Non-retryable processing failure prevented audit completion"),
            Map.entry("UNEXPECTED_WORKER_ERROR", "Unexpected internal worker error occurred during audit processing")
    );

    private final PiiRedactor piiRedactor;

    public SafeFailureReasonSanitizer(PiiRedactor piiRedactor) {
        this.piiRedactor = piiRedactor;
    }

    /**
     * Normalizes an error code to a bounded uppercase token [A-Z0-9_], rejecting freeform text.
     */
    public String sanitizeErrorCode(String rawErrorCode, String fallbackCode) {
        String candidate = (rawErrorCode != null && !rawErrorCode.isBlank()) ? rawErrorCode : fallbackCode;
        if (candidate == null || candidate.isBlank()) {
            return "PROCESSING_ERROR";
        }
        String cleaned = candidate.trim()
                .toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9_]", "_")
                .replaceAll("_+", "_");
        if (cleaned.isBlank()) {
            return "PROCESSING_ERROR";
        }
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    /**
     * Maps structured errorCode / errorCategory strictly to a safe operational description.
     * Intentionally ignores raw exception messages so sensitive data cannot enter persistence or APIs.
     */
    public String toSafeDescription(String errorCode, String errorCategory) {
        String safeCode = sanitizeErrorCode(errorCode, errorCategory);
        String mapped = SAFE_DESCRIPTIONS.get(safeCode);
        if (mapped != null) {
            return mapped;
        }
        String safeCategory = sanitizeErrorCode(errorCategory, "PROCESSING_ERROR");
        String categoryMapped = SAFE_DESCRIPTIONS.get(safeCategory);
        if (categoryMapped != null) {
            return categoryMapped + " (code=" + safeCode + ")";
        }
        return "Audit processing failed with structured error code: " + safeCode;
    }

    /**
     * Defense-in-depth redaction applied when serializing stored failure reasons out of DLQ APIs.
     */
    public String redactForDisplay(String storedReason) {
        if (storedReason == null || storedReason.isBlank()) {
            return "Audit processing failed";
        }
        String redacted = piiRedactor.redact(storedReason);
        return redacted.length() > 300 ? redacted.substring(0, 300) : redacted;
    }
}

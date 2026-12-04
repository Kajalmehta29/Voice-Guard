package com.voiceguard.policy.redaction;

/**
 * Redacts customer PII from raw voice transcripts before redacted storage or external LLM calls.
 * Kept behind an interface so production deployments can plug in NER/DLP services alongside regex rules.
 */
public interface PiiRedactor {

    String redact(String rawText);
}

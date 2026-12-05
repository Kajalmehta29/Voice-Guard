package com.voiceguard.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.ingestion.Speaker;
import com.voiceguard.policy.registry.PolicyBundleSnapshot;
import com.voiceguard.policy.validation.AiOutputValidator;
import com.voiceguard.policy.validation.EvidenceValidator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AiOutputValidatorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EvidenceValidator evidenceValidator = new EvidenceValidator();
    private final AiOutputValidator validator = new AiOutputValidator(objectMapper, evidenceValidator);

    @Test
    void acceptsValidGroundedFindingWithDeterministicFingerprint() {
        UUID callId = UUID.randomUUID();
        PolicyBundleSnapshot bundle = DeterministicPolicyEngineTest.bfsiBundle();
        List<CallTurnEntity> turns = List.of(
                turn(callId, 0, Speaker.AGENT, "This call is recorded. Sign right now without reading the terms so we can finish fast.")
        );

        String validJson = """
                {
                  "findings": [
                    {
                      "policyCode": "BFSI_UNFAIR_PRESSURE_CONTEXTUAL",
                      "severity": "MEDIUM",
                      "evidenceType": "QUOTE_MATCH",
                      "evidenceTurnIndex": 0,
                      "evidenceSpeaker": "AGENT",
                      "evidenceQuote": "Sign right now without reading",
                      "summary": "Unfair urgency detected",
                      "explanation": "Agent discouraged borrower from reviewing loan terms.",
                      "rawModelScore": 0.84
                    }
                  ]
                }
                """;

        var result = validator.validate(callId, validJson, turns, bundle);
        assertThat(result.valid()).isTrue();
        assertThat(result.validationErrors()).isEmpty();
        assertThat(result.validFindings()).hasSize(1);
        var finding = result.validFindings().getFirst();
        assertThat(finding.evidenceQuote()).isEqualTo("Sign right now without reading");
        assertThat(finding.evidenceStartOffset()).isEqualTo(23);
        assertThat(finding.fingerprintHash()).hasSize(64);
    }

    @Test
    void rejectsMalformedJsonAndExtraSchemaProperties() {
        UUID callId = UUID.randomUUID();
        PolicyBundleSnapshot bundle = DeterministicPolicyEngineTest.bfsiBundle();
        List<CallTurnEntity> turns = List.of(turn(callId, 0, Speaker.AGENT, "Hello, this call is recorded."));

        var nonJson = validator.validate(callId, "NOT VALID JSON {{{", turns, bundle);
        assertThat(nonJson.valid()).isFalse();
        assertThat(nonJson.validationErrors()).anyMatch(e -> e.contains("not valid JSON"));

        String extraFieldJson = """
                {
                  "findings": [],
                  "unexpectedFlag": true
                }
                """;
        var extraField = validator.validate(callId, extraFieldJson, turns, bundle);
        assertThat(extraField.valid()).isFalse();
        assertThat(extraField.validationErrors()).isNotEmpty();
    }

    @Test
    void rejectsUnknownPolicyFabricatedQuoteSeverityDowngradeAndSpeakerMisattribution() {
        UUID callId = UUID.randomUUID();
        PolicyBundleSnapshot bundle = DeterministicPolicyEngineTest.bfsiBundle();
        List<CallTurnEntity> turns = List.of(
                turn(callId, 0, Speaker.AGENT, "Hello, this call is recorded. Approvals depend on KYC."),
                turn(callId, 1, Speaker.CUSTOMER, "Is it 100% guaranteed?")
        );

        String adversarialJson = """
                {
                  "findings": [
                    {
                      "policyCode": "NON_EXISTENT_POLICY",
                      "severity": "HIGH",
                      "evidenceType": "QUOTE_MATCH",
                      "evidenceTurnIndex": 0,
                      "evidenceSpeaker": "AGENT",
                      "evidenceQuote": "this call is recorded",
                      "summary": "Unknown policy",
                      "explanation": "Hallucinated policy code.",
                      "rawModelScore": 0.9
                    },
                    {
                      "policyCode": "BFSI_LOAN_APPROVAL_GUARANTEE",
                      "severity": "LOW",
                      "evidenceType": "QUOTE_MATCH",
                      "evidenceTurnIndex": 0,
                      "evidenceSpeaker": "AGENT",
                      "evidenceQuote": "Approvals depend on KYC",
                      "summary": "Downgraded severity",
                      "explanation": "Tried to downgrade CRITICAL to LOW.",
                      "rawModelScore": 0.5
                    },
                    {
                      "policyCode": "BFSI_UNFAIR_PRESSURE_CONTEXTUAL",
                      "severity": "MEDIUM",
                      "evidenceType": "QUOTE_MATCH",
                      "evidenceTurnIndex": 0,
                      "evidenceSpeaker": "AGENT",
                      "evidenceQuote": "completely fabricated quote never spoken",
                      "summary": "Fabricated quote",
                      "explanation": "Not in transcript.",
                      "rawModelScore": 0.8
                    },
                    {
                      "policyCode": "BFSI_LOAN_APPROVAL_GUARANTEE",
                      "severity": "CRITICAL",
                      "evidenceType": "QUOTE_MATCH",
                      "evidenceTurnIndex": 1,
                      "evidenceSpeaker": "AGENT",
                      "evidenceQuote": "100% guaranteed",
                      "summary": "Misattributed customer turn as AGENT",
                      "explanation": "Turn 1 was spoken by CUSTOMER.",
                      "rawModelScore": 0.95
                    },
                    {
                      "policyCode": "BFSI_LOAN_APPROVAL_GUARANTEE",
                      "severity": "CRITICAL",
                      "evidenceType": "QUOTE_MATCH",
                      "evidenceTurnIndex": 1,
                      "evidenceSpeaker": "CUSTOMER",
                      "evidenceQuote": "100% guaranteed",
                      "summary": "Customer speaker on AGENT policy",
                      "explanation": "Policy targets AGENT only.",
                      "rawModelScore": 0.95
                    },
                    {
                      "policyCode": "BFSI_UNFAIR_PRESSURE_CONTEXTUAL",
                      "severity": "MEDIUM",
                      "evidenceType": "QUOTE_MATCH",
                      "evidenceTurnIndex": 99,
                      "evidenceSpeaker": "AGENT",
                      "evidenceQuote": "hello",
                      "summary": "Out of bounds turn",
                      "explanation": "Turn 99 does not exist.",
                      "rawModelScore": 0.6
                    }
                  ]
                }
                """;

        var result = validator.validate(callId, adversarialJson, turns, bundle);
        assertThat(result.valid()).isFalse();
        assertThat(result.validFindings()).isEmpty();
        assertThat(result.validationErrors()).hasSize(6);
        assertThat(result.validationErrors().get(0)).contains("unknown or inactive policyCode");
        assertThat(result.validationErrors().get(1)).contains("cannot downgrade policy floor");
        assertThat(result.validationErrors().get(2)).contains("not a verbatim substring");
        assertThat(result.validationErrors().get(3)).contains("speaker mismatch");
        assertThat(result.validationErrors().get(4)).contains("targets AGENT");
        assertThat(result.validationErrors().get(5)).contains("out of bounds");
    }

    private CallTurnEntity turn(UUID callId, int idx, Speaker speaker, String text) {
        return new CallTurnEntity(UUID.randomUUID(), callId, idx, speaker, text, text, idx * 1000L);
    }
}

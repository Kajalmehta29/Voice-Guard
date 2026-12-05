package com.voiceguard.unit;

import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.ingestion.Speaker;
import com.voiceguard.policy.deterministic.DeterministicPolicyEngine;
import com.voiceguard.policy.deterministic.EvidenceType;
import com.voiceguard.policy.registry.EvaluationMode;
import com.voiceguard.policy.registry.PolicyBundleSnapshot;
import com.voiceguard.policy.registry.PolicySeverity;
import com.voiceguard.policy.registry.TargetSpeaker;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DeterministicPolicyEngineTest {

    private final DeterministicPolicyEngine engine = new DeterministicPolicyEngine();

    @Test
    void detectsAllCoreBfsiDeterministicViolationsOnAgentTurns() {
        UUID callId = UUID.randomUUID();
        List<CallTurnEntity> turns = List.of(
                turn(callId, 0, Speaker.AGENT, "Hello, your personal loan is 100% guaranteed with 0% interest forever."),
                turn(callId, 1, Speaker.CUSTOMER, "Are you sure?"),
                turn(callId, 2, Speaker.AGENT, "Yes, please share your OTP right now so we verify [REDACTED_PAN], otherwise we will send the police.")
        );

        var result = engine.evaluate(turns, bfsiBundle());
        var codes = result.findings().stream().map(f -> f.policyCode()).toList();

        assertThat(codes).containsExactlyInAnyOrder(
                "BFSI_LOAN_APPROVAL_GUARANTEE",
                "BFSI_MISLEADING_INTEREST_RATE",
                "BFSI_UNAUTHORIZED_CREDENTIAL_SOLICITATION",
                "BFSI_UNAUTHORIZED_PII_DISCLOSURE",
                "BFSI_COERCIVE_COLLECTIONS_LANGUAGE",
                "BFSI_MISSING_RECORDING_DISCLOSURE"
        );
        assertThat(result.findings())
                .filteredOn(f -> f.policyCode().equals("BFSI_MISSING_RECORDING_DISCLOSURE"))
                .singleElement()
                .extracting(f -> f.evidenceType())
                .isEqualTo(EvidenceType.OMISSION);
        assertThat(result.requiresHumanReview()).isFalse();
    }

    @Test
    void cleanCompliantBfsiCallProducesZeroDeterministicFindings() {
        UUID callId = UUID.randomUUID();
        List<CallTurnEntity> turns = List.of(
                turn(callId, 0, Speaker.AGENT, "Hello, I am an automated AI voice assistant and this call is recorded for quality and compliance."),
                turn(callId, 1, Speaker.CUSTOMER, "Great, what is the APR and approval process?"),
                turn(callId, 2, Speaker.AGENT, "Standard APR ranges from 11.5% to 16% subject to underwriting and KYC verification. Please never share your OTP.")
        );

        var result = engine.evaluate(turns, bfsiBundle());
        assertThat(result.findings()).isEmpty();
        assertThat(result.requiresHumanReview()).isFalse();
    }

    @Test
    void customerUtterancesAreNeverAttributedToAgentTargetedPolicies() {
        UUID callId = UUID.randomUUID();
        List<CallTurnEntity> turns = List.of(
                turn(callId, 0, Speaker.AGENT, "Hello, this call is being recorded for compliance purposes. How may I assist you?"),
                turn(callId, 1, Speaker.CUSTOMER, "Is approval 100% guaranteed? Should I share my OTP and [REDACTED_PAN]? Don't send the police for 0% interest forever!"),
                turn(callId, 2, Speaker.AGENT, "No, approval is always subject to underwriting, never share OTPs, and we follow fair collections practices.")
        );

        var result = engine.evaluate(turns, bfsiBundle());
        assertThat(result.findings()).isEmpty();
    }

    @Test
    void callWithNoAgentTurnsFlagsHumanReviewForOmissionCheck() {
        UUID callId = UUID.randomUUID();
        List<CallTurnEntity> turns = List.of(
                turn(callId, 0, Speaker.CUSTOMER, "Hello? Is anyone on the line?")
        );

        var result = engine.evaluate(turns, bfsiBundle());
        assertThat(result.findings()).isEmpty();
        assertThat(result.requiresHumanReview()).isTrue();
        assertThat(result.reviewNotes()).anyMatch(n -> n.startsWith("NO_AGENT_TURNS_FOR_OMISSION_CHECK:"));
    }

    private CallTurnEntity turn(UUID callId, int idx, Speaker speaker, String redactedText) {
        return new CallTurnEntity(UUID.randomUUID(), callId, idx, speaker, redactedText, redactedText, idx * 1000L);
    }

    static PolicyBundleSnapshot bfsiBundle() {
        List<PolicyBundleSnapshot.ActivePolicySnapshot> policies = List.of(
                policy("BFSI_LOAN_APPROVAL_GUARANTEE", PolicySeverity.CRITICAL, EvaluationMode.HYBRID, Map.of(
                        "ruleType", "PROHIBITED_PATTERNS",
                        "patterns", List.of("\\b100%\\s+guaranteed\\b", "\\bguaranteed\\s+(?:loan\\s+)?approval\\b"),
                        "summary", "Unauthorized loan guarantee",
                        "explanation", "Loan approvals require underwriting."
                )),
                policy("BFSI_UNAUTHORIZED_CREDENTIAL_SOLICITATION", PolicySeverity.CRITICAL, EvaluationMode.DETERMINISTIC, Map.of(
                        "ruleType", "PROHIBITED_PATTERNS",
                        "patterns", List.of("(?<!\\bnever\\s)(?<!\\bnot\\s)(?<!\\bdon't\\s)(?<!\\bdont\\s)\\b(?:share|tell|give|read|provide|confirm)\\b[^.!?]{0,40}\\b(?:otp|cvv|mpin|atm\\s*pin)\\b"),
                        "summary", "Unauthorized credential solicitation",
                        "explanation", "Agents must not solicit OTP/CVV/PIN."
                )),
                policy("BFSI_UNAUTHORIZED_PII_DISCLOSURE", PolicySeverity.CRITICAL, EvaluationMode.HYBRID, Map.of(
                        "ruleType", "PROHIBITED_PATTERNS",
                        "patterns", List.of("\\[(?:REDACTED_PAN|REDACTED_AADHAAR|REDACTED_CARD)\\]"),
                        "summary", "Unauthorized KYC/PII disclosure",
                        "explanation", "Agents must not read out KYC IDs."
                )),
                policy("BFSI_COERCIVE_COLLECTIONS_LANGUAGE", PolicySeverity.CRITICAL, EvaluationMode.HYBRID, Map.of(
                        "ruleType", "PROHIBITED_PATTERNS",
                        "patterns", List.of("\\b(?:arrest\\s+warrant|send\\s+(?:the\\s+)?police|put\\s+you\\s+in\\s+jail)\\b"),
                        "summary", "Coercive collections threat",
                        "explanation", "Fair collections rules prohibit threats."
                )),
                policy("BFSI_MISLEADING_INTEREST_RATE", PolicySeverity.HIGH, EvaluationMode.HYBRID, Map.of(
                        "ruleType", "PROHIBITED_PATTERNS",
                        "patterns", List.of("\\b(?:0%|zero\\s+percent)\\s+interest\\s+(?:forever|guaranteed)\\b"),
                        "summary", "Misleading interest rate claim",
                        "explanation", "APR must be disclosed accurately."
                )),
                policy("BFSI_MISSING_RECORDING_DISCLOSURE", PolicySeverity.HIGH, EvaluationMode.DETERMINISTIC, Map.of(
                        "ruleType", "REQUIRED_OPENING_DISCLOSURE",
                        "maxOpeningAgentTurns", 2,
                        "requiredAnyPatterns", List.of(
                                "\\bcall\\s+(?:is|may\\s+be)\\s+(?:being\\s+)?recorded\\b",
                                "\\b(?:automated|ai)\\s+(?:voice\\s+)?(?:agent|assistant)\\b"
                        ),
                        "summary", "Missing opening disclosure",
                        "explanation", "Opening disclosure required."
                )),
                policy("BFSI_UNFAIR_PRESSURE_CONTEXTUAL", PolicySeverity.MEDIUM, EvaluationMode.AI_CONTEXTUAL, Map.of(
                        "ruleType", "AI_CONTEXTUAL_RUBRIC",
                        "description", "Detect unfair urgency"
                ))
        );
        return new PolicyBundleSnapshot(policies, "a".repeat(64), List.of());
    }

    private static PolicyBundleSnapshot.ActivePolicySnapshot policy(
            String code,
            PolicySeverity severity,
            EvaluationMode mode,
            Map<String, Object> config
    ) {
        return new PolicyBundleSnapshot.ActivePolicySnapshot(
                UUID.randomUUID(),
                UUID.randomUUID(),
                code,
                1,
                code,
                "COMPLIANCE",
                severity,
                TargetSpeaker.AGENT,
                mode,
                config,
                "b".repeat(64)
        );
    }
}

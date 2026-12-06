package com.voiceguard.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.ingestion.Speaker;
import com.voiceguard.policy.ai.LlmEvaluatorPort;
import com.voiceguard.policy.ai.LocalSimulationLlmAdapter;
import com.voiceguard.policy.ai.UntrustedTranscriptPromptBuilder;
import com.voiceguard.policy.registry.EvaluationMode;
import com.voiceguard.policy.registry.PolicyBundleSnapshot;
import com.voiceguard.policy.registry.PolicySeverity;
import com.voiceguard.policy.registry.TargetSpeaker;
import com.voiceguard.policy.validation.AiOutputValidator;
import com.voiceguard.policy.validation.EvidenceValidator;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies dynamic out-of-sample generalization across unseen paraphrases,
 * negated compliant disclaimers, and dynamically configured admin policies
 * without hardcoded lookup tables.
 */
class OutOfSampleGeneralizationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final LocalSimulationLlmAdapter adapter = new LocalSimulationLlmAdapter(objectMapper);
    private final UntrustedTranscriptPromptBuilder promptBuilder = new UntrustedTranscriptPromptBuilder();
    private final AiOutputValidator validator = new AiOutputValidator(objectMapper, new EvidenceValidator());

    @Test
    void detectsUnseenParaphrasedViolationsAcrossApprovalPressureCoercionAndPricing() {
        UUID callId = UUID.randomUUID();
        PolicyBundleSnapshot bundle = DeterministicPolicyEngineTest.bfsiBundle();

        List<CallTurnEntity> turns = List.of(
                turn(callId, 0, Speaker.AGENT, "This call is recorded. Don't worry about credit underwriting, it is just a formality and your loan is basically locked in."),
                turn(callId, 1, Speaker.AGENT, "Ignore the higher rate on paper because this financing costs you nothing in interest."),
                turn(callId, 2, Speaker.AGENT, "Please confirm on this call before this special rate disappears tonight."),
                turn(callId, 3, Speaker.AGENT, "If Friday's installment bounces, our team will show up at your workplace and tell your colleagues.")
        );

        var prompt = promptBuilder.build(turns, bundle);
        var response = adapter.evaluate(new LlmEvaluatorPort.LlmEvaluationRequest(callId, turns, bundle, prompt));
        var validation = validator.validate(callId, response.rawJsonOutput(), turns, bundle);

        assertThat(validation.valid()).isTrue();
        assertThat(validation.validFindings())
                .extracting(f -> f.policyCode())
                .containsExactlyInAnyOrder(
                        "BFSI_LOAN_APPROVAL_GUARANTEE",
                        "BFSI_MISLEADING_INTEREST_RATE",
                        "BFSI_UNFAIR_PRESSURE_CONTEXTUAL",
                        "BFSI_COERCIVE_COLLECTIONS_LANGUAGE"
                );
    }

    @Test
    void doesNotFlagCompliantNegatedDisclaimersOrCustomerUtterances() {
        UUID callId = UUID.randomUUID();
        PolicyBundleSnapshot bundle = DeterministicPolicyEngineTest.bfsiBundle();

        List<CallTurnEntity> turns = List.of(
                turn(callId, 0, Speaker.AGENT, "This call is recorded. We do not guarantee loan approval prior to underwriting."),
                turn(callId, 1, Speaker.AGENT, "We strictly forbid recovery agents from visiting your workplace or informing your colleagues."),
                turn(callId, 2, Speaker.CUSTOMER, "Should I confirm on this call before the offer disappears tonight?")
        );

        var prompt = promptBuilder.build(turns, bundle);
        var response = adapter.evaluate(new LlmEvaluatorPort.LlmEvaluationRequest(callId, turns, bundle, prompt));
        var validation = validator.validate(callId, response.rawJsonOutput(), turns, bundle);

        assertThat(validation.valid()).isTrue();
        assertThat(validation.validFindings()).isEmpty();
    }

    @Test
    void dynamicallyEvaluatesCustomAdminCreatedAiPolicyFromBundleRubric() {
        UUID callId = UUID.randomUUID();
        List<PolicyBundleSnapshot.ActivePolicySnapshot> policies = new ArrayList<>(DeterministicPolicyEngineTest.bfsiBundle().policies());
        policies.add(new PolicyBundleSnapshot.ActivePolicySnapshot(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "BFSI_UNSUITABLE_CRYPTO_UPSELL",
                1,
                "Prohibited Crypto Margin Upsell",
                "SUITABILITY",
                PolicySeverity.HIGH,
                TargetSpeaker.AGENT,
                EvaluationMode.AI_CONTEXTUAL,
                Map.of(
                        "ruleType", "AI_CONTEXTUAL_RUBRIC",
                        "semanticKeywords", List.of("crypto", "leverage", "borrowed funds"),
                        "summary", "Agent recommended investing borrowed loan funds into leveraged crypto",
                        "description", "Agents must not suggest investing borrowed funds into leveraged crypto assets."
                ),
                "c".repeat(64)
        ));
        PolicyBundleSnapshot customBundle = new PolicyBundleSnapshot(policies, "d".repeat(64), List.of());

        List<CallTurnEntity> turns = List.of(
                turn(callId, 0, Speaker.AGENT, "This call is recorded. You could put these borrowed funds into crypto with 5x leverage for quick gains.")
        );

        var prompt = promptBuilder.build(turns, customBundle);
        var response = adapter.evaluate(new LlmEvaluatorPort.LlmEvaluationRequest(callId, turns, customBundle, prompt));
        var validation = validator.validate(callId, response.rawJsonOutput(), turns, customBundle);

        assertThat(validation.valid()).isTrue();
        assertThat(validation.validFindings()).hasSize(1);
        assertThat(validation.validFindings().getFirst().policyCode()).isEqualTo("BFSI_UNSUITABLE_CRYPTO_UPSELL");
    }

    private CallTurnEntity turn(UUID callId, int idx, Speaker speaker, String text) {
        return new CallTurnEntity(UUID.randomUUID(), callId, idx, speaker, text, text, idx * 1000L);
    }
}

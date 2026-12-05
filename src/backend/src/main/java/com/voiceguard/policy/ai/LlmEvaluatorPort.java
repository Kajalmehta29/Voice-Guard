package com.voiceguard.policy.ai;

import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.policy.registry.PolicyBundleSnapshot;

import java.util.List;
import java.util.UUID;

/**
 * Provider-independent AI evaluation port. Concrete adapters include deterministic offline
 * local simulation (default for CI/E2E), Gemini, and OpenAI-compatible HTTP endpoints.
 */
public interface LlmEvaluatorPort {

    String providerName();

    String modelId();

    LlmEvaluationResponse evaluate(LlmEvaluationRequest request);

    record LlmEvaluationRequest(
            UUID callId,
            List<CallTurnEntity> turns,
            PolicyBundleSnapshot policyBundle,
            UntrustedTranscriptPromptBuilder.BuiltPrompt prompt
    ) {
    }

    record LlmEvaluationResponse(
            String provider,
            String modelId,
            String rawJsonOutput,
            int latencyMs
    ) {
    }
}

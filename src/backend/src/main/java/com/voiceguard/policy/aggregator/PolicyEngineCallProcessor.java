package com.voiceguard.policy.aggregator;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.ingestion.CallTurnRepository;
import com.voiceguard.ingestion.ComplianceOutcome;
import com.voiceguard.policy.ai.LlmEvaluationProperties;
import com.voiceguard.policy.ai.LlmEvaluatorPort;
import com.voiceguard.policy.ai.LlmProviderException;
import com.voiceguard.policy.ai.UntrustedTranscriptPromptBuilder;
import com.voiceguard.policy.deterministic.DeterministicPolicyEngine;
import com.voiceguard.policy.redaction.PiiRedactor;
import com.voiceguard.policy.registry.PolicyBundleSnapshot;
import com.voiceguard.policy.registry.PolicyRegistryService;
import com.voiceguard.policy.validation.AiOutputValidator;
import com.voiceguard.policy.validation.EvidenceValidator;
import com.voiceguard.policy.validation.ValidatedFinding;
import com.voiceguard.worker.CallAuditProcessor;
import com.voiceguard.worker.SafeFailureReasonSanitizer;
import com.voiceguard.worker.TransientProcessingException;
import com.voiceguard.worker.WorkerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Deterministic-first hybrid BFSI policy engine processor invoked by the Redis Streams worker.
 *
 * <p>Execution guarantees:
 * <ol>
 *   <li>Pins an immutable {@link PolicyBundleSnapshot} at the start of evaluation.</li>
 *   <li>Stage 1 ({@link DeterministicPolicyEngine}) ALWAYS runs first on redacted transcript turns.</li>
 *   <li>Stage 2 ({@link LlmEvaluatorPort}) receives ONLY redacted transcript turns wrapped in
 *       per-request random-nonce boundaries and is strictly validated by {@link AiOutputValidator}.</li>
 *   <li>AI timeouts, provider failures, or malformed/fabricated outputs NEVER discard Stage 1
 *       deterministic findings and NEVER mark a call {@code COMPLIANT} (routed to
 *       {@code NEEDS_HUMAN_REVIEW} with {@code NON_COMPLIANT} or {@code INDETERMINATE}).</li>
 * </ol>
 */
@Service
public class PolicyEngineCallProcessor implements CallAuditProcessor {

    private static final Logger log = LoggerFactory.getLogger(PolicyEngineCallProcessor.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final CallTurnRepository turnRepository;
    private final PolicyRegistryService policyRegistryService;
    private final DeterministicPolicyEngine deterministicEngine;
    private final EvidenceValidator evidenceValidator;
    private final UntrustedTranscriptPromptBuilder promptBuilder;
    private final LlmEvaluatorPort llmEvaluator;
    private final AiOutputValidator aiOutputValidator;
    private final AuditEvaluationPersistenceService persistenceService;
    private final LlmEvaluationProperties llmProperties;
    private final WorkerProperties workerProperties;
    private final SafeFailureReasonSanitizer failureSanitizer;
    private final PiiRedactor piiRedactor;
    private final ObjectMapper objectMapper;

    public PolicyEngineCallProcessor(
            CallTurnRepository turnRepository,
            PolicyRegistryService policyRegistryService,
            DeterministicPolicyEngine deterministicEngine,
            EvidenceValidator evidenceValidator,
            UntrustedTranscriptPromptBuilder promptBuilder,
            LlmEvaluatorPort llmEvaluator,
            AiOutputValidator aiOutputValidator,
            AuditEvaluationPersistenceService persistenceService,
            LlmEvaluationProperties llmProperties,
            WorkerProperties workerProperties,
            SafeFailureReasonSanitizer failureSanitizer,
            PiiRedactor piiRedactor,
            ObjectMapper objectMapper
    ) {
        this.turnRepository = turnRepository;
        this.policyRegistryService = policyRegistryService;
        this.deterministicEngine = deterministicEngine;
        this.evidenceValidator = evidenceValidator;
        this.promptBuilder = promptBuilder;
        this.llmEvaluator = llmEvaluator;
        this.aiOutputValidator = aiOutputValidator;
        this.persistenceService = persistenceService;
        this.llmProperties = llmProperties;
        this.workerProperties = workerProperties;
        this.failureSanitizer = failureSanitizer;
        this.piiRedactor = piiRedactor;
        this.objectMapper = objectMapper;
    }

    @Override
    public ProcessingResult process(AuditCallEntity call, int attemptNumber) {
        Instant startedAt = Instant.now();
        long startNanos = System.nanoTime();

        PolicyBundleSnapshot bundle = policyRegistryService.loadActivePolicyBundle();
        List<CallTurnEntity> turns = turnRepository.findByCallIdOrderByTurnIndexAsc(call.getId());

        if (turns.isEmpty()) {
            AuditExecutionEntity execution = buildExecution(
                    call,
                    attemptNumber,
                    bundle,
                    DeterministicExecutionStatus.SUCCEEDED,
                    AiExecutionStatus.SKIPPED,
                    llmEvaluator.providerName(),
                    llmEvaluator.modelId(),
                    null,
                    elapsedMs(startNanos),
                    null,
                    List.of("EMPTY_TRANSCRIPT"),
                    startedAt
            );
            persistenceService.persistExecutionAndFindings(
                    call.getId(), call.getProcessingGeneration(), attemptNumber, execution, List.of()
            );
            return ProcessingResult.needsHumanReview(
                    ComplianceOutcome.INDETERMINATE,
                    "EMPTY_TRANSCRIPT",
                    "Transcript contains no turns"
            );
        }

        // Stage 1: Deterministic rule evaluation (always runs unconditionally first on redactedText)
        DeterministicPolicyEngine.DeterministicResult detResult = deterministicEngine.evaluate(turns, bundle);
        EvidenceValidator.ValidationOutcome detValidation =
                evidenceValidator.validateAll(call.getId(), turns, bundle, detResult.findings());
        List<ValidatedFinding> deterministicFindings = detValidation.validFindings();

        List<String> validationErrors = new ArrayList<>(detValidation.errors());
        validationErrors.addAll(detResult.reviewNotes());

        boolean hasAiPolicies = bundle.policies().stream().anyMatch(p -> p.evaluationMode().includesAi());
        if (!hasAiPolicies) {
            AuditExecutionEntity execution = buildExecution(
                    call,
                    attemptNumber,
                    bundle,
                    DeterministicExecutionStatus.SUCCEEDED,
                    AiExecutionStatus.SKIPPED,
                    llmEvaluator.providerName(),
                    llmEvaluator.modelId(),
                    null,
                    elapsedMs(startNanos),
                    null,
                    validationErrors.isEmpty() ? null : validationErrors,
                    startedAt
            );
            persistenceService.persistExecutionAndFindings(
                    call.getId(), call.getProcessingGeneration(), attemptNumber, execution, deterministicFindings
            );
            return finalizeWhenAiHealthyOrSkipped(deterministicFindings, detResult.requiresHumanReview());
        }

        // Stage 2: Isolated AI contextual evaluation on redacted transcript with nonce boundaries
        UntrustedTranscriptPromptBuilder.BuiltPrompt prompt = promptBuilder.build(turns, bundle);
        long aiStartNanos = System.nanoTime();
        LlmEvaluatorPort.LlmEvaluationResponse aiResponse;
        try {
            aiResponse = llmEvaluator.evaluate(new LlmEvaluatorPort.LlmEvaluationRequest(
                    call.getId(),
                    turns,
                    bundle,
                    prompt
            ));
        } catch (LlmProviderException providerEx) {
            int aiLatencyMs = elapsedMs(aiStartNanos);
            AiExecutionStatus aiStatus = providerEx.isTimeout() ? AiExecutionStatus.TIMEOUT : AiExecutionStatus.FAILED;
            String safeCode = failureSanitizer.sanitizeErrorCode(providerEx.getErrorCode(), "AI_EVALUATION_FAILED");
            validationErrors.add(safeCode);

            boolean willRetry = providerEx.isRetryable() && attemptNumber < workerProperties.getMaxAttempts();
            AuditExecutionEntity execution = buildExecution(
                    call,
                    attemptNumber,
                    bundle,
                    DeterministicExecutionStatus.SUCCEEDED,
                    aiStatus,
                    llmEvaluator.providerName(),
                    llmEvaluator.modelId(),
                    aiLatencyMs,
                    elapsedMs(startNanos),
                    null,
                    validationErrors,
                    startedAt
            );

            if (willRetry) {
                // Record failed attempt execution metadata, then retry via Phase 3 exponential backoff
                persistenceService.persistExecutionAndFindings(
                        call.getId(), call.getProcessingGeneration(), attemptNumber, execution, List.of()
                );
                log.warn("Retryable LLM evaluation failure [callId={}, attempt={}, errorCode={}, timeout={}]",
                        call.getId(), attemptNumber, safeCode, providerEx.isTimeout());
                throw new TransientProcessingException(safeCode, "AI evaluation transient failure", providerEx);
            }

            // Final attempt or non-retryable failure: NEVER lose deterministic findings, NEVER mark COMPLIANT
            persistenceService.persistExecutionAndFindings(
                    call.getId(), call.getProcessingGeneration(), attemptNumber, execution, deterministicFindings
            );
            log.warn("AI evaluation failed without further retries; preserving {} deterministic findings and routing to NEEDS_HUMAN_REVIEW [callId={}, errorCode={}]",
                    deterministicFindings.size(), call.getId(), safeCode);
            ComplianceOutcome outcome = deterministicFindings.isEmpty()
                    ? ComplianceOutcome.INDETERMINATE
                    : ComplianceOutcome.NON_COMPLIANT;
            return ProcessingResult.needsHumanReview(
                    outcome,
                    safeCode,
                    "AI evaluation unavailable; routed to human review"
            );
        }

        // Strict JSON Schema + Evidence Grounding validation on AI response
        AiOutputValidator.AiValidationResult aiValidation =
                aiOutputValidator.validate(call.getId(), aiResponse.rawJsonOutput(), turns, bundle);
        Map<String, Object> safeRawAiJson = toSafeRawAiJson(aiResponse.rawJsonOutput(), aiValidation.parsedJson());

        if (!aiValidation.valid()) {
            validationErrors.addAll(aiValidation.validationErrors());
            AuditExecutionEntity execution = buildExecution(
                    call,
                    attemptNumber,
                    bundle,
                    DeterministicExecutionStatus.SUCCEEDED,
                    AiExecutionStatus.MALFORMED_OUTPUT,
                    aiResponse.provider(),
                    aiResponse.modelId(),
                    Math.max(0, aiResponse.latencyMs()),
                    elapsedMs(startNanos),
                    safeRawAiJson,
                    validationErrors,
                    startedAt
            );
            // Discard invalid AI output, preserve ALL Stage 1 deterministic findings, never mark COMPLIANT
            persistenceService.persistExecutionAndFindings(
                    call.getId(), call.getProcessingGeneration(), attemptNumber, execution, deterministicFindings
            );
            log.warn("AI output rejected by strict schema/evidence validation; preserving {} deterministic findings [callId={}, errorCount={}]",
                    deterministicFindings.size(), call.getId(), aiValidation.validationErrors().size());
            ComplianceOutcome outcome = deterministicFindings.isEmpty()
                    ? ComplianceOutcome.INDETERMINATE
                    : ComplianceOutcome.NON_COMPLIANT;
            return ProcessingResult.needsHumanReview(
                    outcome,
                    "MALFORMED_AI_OUTPUT",
                    "AI output failed strict schema or evidence validation"
            );
        }

        // Merge deterministic + validated AI findings
        List<ValidatedFinding> combinedFindings = new ArrayList<>(deterministicFindings.size() + aiValidation.validFindings().size());
        combinedFindings.addAll(deterministicFindings);
        combinedFindings.addAll(aiValidation.validFindings());

        AuditExecutionEntity execution = buildExecution(
                call,
                attemptNumber,
                bundle,
                DeterministicExecutionStatus.SUCCEEDED,
                AiExecutionStatus.SUCCEEDED,
                aiResponse.provider(),
                aiResponse.modelId(),
                Math.max(0, aiResponse.latencyMs()),
                elapsedMs(startNanos),
                safeRawAiJson,
                validationErrors.isEmpty() ? null : validationErrors,
                startedAt
        );
        persistenceService.persistExecutionAndFindings(
                call.getId(), call.getProcessingGeneration(), attemptNumber, execution, combinedFindings
        );

        return finalizeWhenAiHealthyOrSkipped(combinedFindings, detResult.requiresHumanReview());
    }

    private ProcessingResult finalizeWhenAiHealthyOrSkipped(
            List<ValidatedFinding> findings,
            boolean deterministicRequiresHumanReview
    ) {
        boolean hasViolations = !findings.isEmpty();
        if (deterministicRequiresHumanReview) {
            return ProcessingResult.needsHumanReview(
                    hasViolations ? ComplianceOutcome.NON_COMPLIANT : ComplianceOutcome.INDETERMINATE,
                    "NO_AGENT_TURNS_FOR_OMISSION_CHECK",
                    "Call has no agent turns to verify mandatory opening disclosure"
            );
        }
        return ProcessingResult.completed(
                hasViolations ? ComplianceOutcome.NON_COMPLIANT : ComplianceOutcome.COMPLIANT
        );
    }

    private AuditExecutionEntity buildExecution(
            AuditCallEntity call,
            int attemptNumber,
            PolicyBundleSnapshot bundle,
            DeterministicExecutionStatus detStatus,
            AiExecutionStatus aiStatus,
            String aiProvider,
            String aiModelId,
            Integer aiLatencyMs,
            int totalLatencyMs,
            Map<String, Object> rawAiOutputJson,
            List<String> validationErrors,
            Instant startedAt
    ) {
        Instant finishedAt = Instant.now();
        return new AuditExecutionEntity(
                UUID.randomUUID(),
                call.getId(),
                call.getProcessingGeneration(),
                attemptNumber,
                truncate(workerProperties.getWorkerId(), 120),
                truncate(llmProperties.getEvaluatorVersion(), 64),
                bundle.snapshotJson(),
                bundle.bundleSha256(),
                detStatus,
                aiStatus,
                truncate(aiProvider != null ? aiProvider : llmProperties.getProvider(), 64),
                truncate(aiModelId != null ? aiModelId : "unknown", 120),
                aiLatencyMs,
                Math.max(0, totalLatencyMs),
                rawAiOutputJson,
                validationErrors,
                finishedAt,
                startedAt,
                finishedAt
        );
    }

    private Map<String, Object> toSafeRawAiJson(String rawOutput, JsonNode parsedJson) {
        if (parsedJson != null && parsedJson.isObject()) {
            try {
                Map<String, Object> rawMap = objectMapper.convertValue(parsedJson, MAP_TYPE);
                return sanitizeMapForStorage(rawMap);
            } catch (IllegalArgumentException ignored) {
                // Fall through to redacted preview
            }
        }
        String preview = rawOutput == null ? "" : piiRedactor.redact(truncate(rawOutput, 400));
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("parseError", true);
        fallback.put("preview", preview);
        return fallback;
    }

    private Map<String, Object> sanitizeMapForStorage(Map<String, Object> input) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            out.put(entry.getKey(), sanitizeValue(entry.getValue()));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private Object sanitizeValue(Object val) {
        if (val instanceof String s) {
            return piiRedactor.redact(s);
        }
        if (val instanceof List<?> list) {
            List<Object> cleaned = new ArrayList<>(list.size());
            for (Object item : list) {
                cleaned.add(sanitizeValue(item));
            }
            return cleaned;
        }
        if (val instanceof Map<?, ?> map) {
            return sanitizeMapForStorage((Map<String, Object>) map);
        }
        return val;
    }

    private int elapsedMs(long startNanos) {
        return (int) Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
    }

    private String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() > max ? s.substring(0, max) : s;
    }
}

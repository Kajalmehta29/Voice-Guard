package com.voiceguard.ingestion.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;
import com.voiceguard.ingestion.Speaker;
import com.voiceguard.policy.aggregator.AiExecutionStatus;
import com.voiceguard.policy.aggregator.DeterministicExecutionStatus;
import com.voiceguard.policy.aggregator.ReviewStatus;
import com.voiceguard.policy.deterministic.DetectionSource;
import com.voiceguard.policy.deterministic.EvidenceType;
import com.voiceguard.policy.registry.PolicySeverity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record CallDetailDto(
        UUID callId,
        String tenantId,
        String sourceSystem,
        String externalCallId,
        UUID agentId,
        String channel,
        CallStatus status,
        ComplianceOutcome complianceOutcome,
        int processingGeneration,
        int attemptCount,
        String lastErrorCode,
        String lastErrorMessage,
        Map<String, Object> metadata,
        Instant callStartedAt,
        Instant callEndedAt,
        Instant ingestedAt,
        Instant completedAt,
        Instant rawPurgedAt,
        boolean rawIncluded,
        List<TurnDto> turns,
        List<ExecutionDto> executions,
        List<ViolationDto> violations
) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TurnDto(
            int turnIndex,
            Speaker speaker,
            String redactedText,
            String rawText,
            Long timestampMs
    ) {
    }

    public record ExecutionDto(
            UUID executionId,
            int processingGeneration,
            int attemptNumber,
            String workerId,
            String evaluatorVersion,
            String policyBundleSha256,
            List<Map<String, Object>> policyBundleSnapshot,
            DeterministicExecutionStatus deterministicStatus,
            AiExecutionStatus aiStatus,
            String aiProvider,
            String aiModelId,
            Integer aiLatencyMs,
            int totalLatencyMs,
            List<String> validationErrors,
            Instant evaluatedAt,
            Instant startedAt,
            Instant finishedAt
    ) {
    }

    public record ViolationDto(
            UUID violationId,
            UUID policyId,
            String policyCode,
            String policyName,
            UUID policyVersionId,
            int policyVersion,
            DetectionSource detectionSource,
            PolicySeverity severity,
            ReviewStatus reviewStatus,
            EvidenceType evidenceType,
            String summary,
            String explanation,
            BigDecimal rawModelScore,
            int evidenceTurnIndex,
            Speaker evidenceSpeaker,
            Integer evidenceStartOffset,
            Integer evidenceEndOffset,
            String evidenceQuote,
            String fingerprintHash,
            Instant createdAt,
            Instant updatedAt
    ) {
    }
}

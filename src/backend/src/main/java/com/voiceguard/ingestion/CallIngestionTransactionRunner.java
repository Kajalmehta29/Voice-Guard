package com.voiceguard.ingestion;

import com.voiceguard.common.audit.AuditLogService;
import com.voiceguard.outbox.OutboxEventWriter;
import com.voiceguard.policy.redaction.PiiRedactor;
import com.voiceguard.security.IngestionClientPrincipal;
import com.voiceguard.security.UserRole;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Executes the atomic PostgreSQL ingestion transaction (agent upsert + audit_calls + call_turns
 * + outbox_events + audit_logs) in its own REQUIRES_NEW boundary so concurrent unique-key races
 * roll back cleanly and allow the caller to resolve the winning committed record.
 */
@Component
public class CallIngestionTransactionRunner {

    private final AgentRepository agentRepository;
    private final AuditCallRepository callRepository;
    private final CallTurnRepository turnRepository;
    private final OutboxEventWriter outboxEventWriter;
    private final AuditLogService auditLogService;
    private final PiiRedactor piiRedactor;

    public CallIngestionTransactionRunner(
            AgentRepository agentRepository,
            AuditCallRepository callRepository,
            CallTurnRepository turnRepository,
            OutboxEventWriter outboxEventWriter,
            AuditLogService auditLogService,
            PiiRedactor piiRedactor
    ) {
        this.agentRepository = agentRepository;
        this.callRepository = callRepository;
        this.turnRepository = turnRepository;
        this.outboxEventWriter = outboxEventWriter;
        this.auditLogService = auditLogService;
        this.piiRedactor = piiRedactor;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AuditCallEntity persistNewCall(
            IngestionClientPrincipal client,
            String idempotencyKey,
            CallPayloadCanonicalizer.NormalizedCall normalized
    ) {
        Instant now = Instant.now();

        agentRepository.insertIfAbsent(
                UUID.randomUUID(),
                client.tenantId(),
                normalized.externalAgentId(),
                normalized.agentName(),
                normalized.agentDomain(),
                normalized.agentModelVersion(),
                now
        );
        AgentEntity agent = agentRepository
                .findByTenantIdAndExternalAgentId(client.tenantId(), normalized.externalAgentId())
                .orElseThrow(() -> new IllegalStateException("Failed to resolve agent after upsert"));

        UUID callId = UUID.randomUUID();
        AuditCallEntity call = new AuditCallEntity(
                callId,
                client.clientId(),
                client.tenantId(),
                client.sourceSystem(),
                idempotencyKey,
                normalized.externalCallId(),
                agent.getId(),
                normalized.channel(),
                CallStatus.INGESTED,
                ComplianceOutcome.PENDING,
                normalized.payloadSha256(),
                normalized.redactedMetadata(),
                normalized.callStartedAt(),
                normalized.callEndedAt(),
                now
        );
        callRepository.saveAndFlush(call);

        List<CallTurnEntity> turnEntities = new ArrayList<>(normalized.turns().size());
        for (CallPayloadCanonicalizer.NormalizedTurn turn : normalized.turns()) {
            String redacted = piiRedactor.redact(turn.text());
            if (redacted == null || redacted.isBlank()) {
                redacted = "[REDACTED]";
            }
            turnEntities.add(new CallTurnEntity(
                    UUID.randomUUID(),
                    callId,
                    turn.turnIndex(),
                    turn.speaker(),
                    turn.text(),
                    redacted,
                    turn.timestampMs()
            ));
        }
        turnRepository.saveAllAndFlush(turnEntities);

        outboxEventWriter.writeCallIngested(
                callId,
                client.tenantId(),
                client.sourceSystem(),
                call.getProcessingGeneration()
        );

        Map<String, Object> afterState = new LinkedHashMap<>();
        afterState.put("status", call.getStatus().name());
        afterState.put("complianceOutcome", call.getComplianceOutcome().name());
        afterState.put("tenantId", client.tenantId());
        afterState.put("sourceSystem", client.sourceSystem());
        afterState.put("externalCallId", call.getExternalCallId());
        afterState.put("turnCount", turnEntities.size());

        auditLogService.record(
                "AUDIT_CALL",
                callId.toString(),
                "CALL_INGESTED",
                client.clientKeyId(),
                UserRole.INGESTION_CLIENT.name(),
                null,
                afterState
        );

        return call;
    }
}

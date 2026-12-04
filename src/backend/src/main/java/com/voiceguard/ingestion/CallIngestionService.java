package com.voiceguard.ingestion;

import com.voiceguard.common.ApiException;
import com.voiceguard.ingestion.dto.BulkIngestRequest;
import com.voiceguard.ingestion.dto.BulkIngestResponse;
import com.voiceguard.ingestion.dto.IngestCallRequest;
import com.voiceguard.ingestion.dto.IngestCallResponse;
import com.voiceguard.ingestion.dto.IngestCallResponse.IdempotencyStatus;
import com.voiceguard.security.IngestionClientPrincipal;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
public class CallIngestionService {

    private static final Logger log = LoggerFactory.getLogger(CallIngestionService.class);

    private final AuditCallRepository callRepository;
    private final CallPayloadCanonicalizer canonicalizer;
    private final CallIngestionTransactionRunner txRunner;
    private final Validator validator;

    public CallIngestionService(
            AuditCallRepository callRepository,
            CallPayloadCanonicalizer canonicalizer,
            CallIngestionTransactionRunner txRunner,
            Validator validator
    ) {
        this.callRepository = callRepository;
        this.canonicalizer = canonicalizer;
        this.txRunner = txRunner;
        this.validator = validator;
    }

    public IngestCallResponse ingestSingle(
            IngestionClientPrincipal client,
            String rawIdempotencyKey,
            IngestCallRequest request
    ) {
        String idempotencyKey = validateIdempotencyKey(rawIdempotencyKey);
        validateBusinessRules(request);

        CallPayloadCanonicalizer.NormalizedCall normalized = canonicalizer.normalizeAndHash(request);

        Optional<IngestCallResponse> existing = resolveExisting(client, idempotencyKey, normalized);
        if (existing.isPresent()) {
            return existing.get();
        }

        try {
            AuditCallEntity created = txRunner.persistNewCall(client, idempotencyKey, normalized);
            log.info("Ingested call [callId={}, tenant={}, source={}, externalCallId={}, turns={}]",
                    created.getId(), client.tenantId(), client.sourceSystem(),
                    created.getExternalCallId(), normalized.turns().size());
            return toResponse(created, IdempotencyStatus.CREATED);
        } catch (DataIntegrityViolationException raceEx) {
            return resolveExisting(client, idempotencyKey, normalized)
                    .orElseThrow(() -> raceEx);
        }
    }

    public BulkIngestResponse ingestBulk(
            IngestionClientPrincipal client,
            BulkIngestRequest bulkRequest
    ) {
        List<BulkIngestResponse.ItemResult> results = new ArrayList<>(bulkRequest.items().size());
        int created = 0;
        int replayed = 0;
        int conflicts = 0;
        int validationFailed = 0;

        for (int i = 0; i < bulkRequest.items().size(); i++) {
            BulkIngestRequest.BulkIngestItem item = bulkRequest.items().get(i);
            String key = item != null && item.idempotencyKey() != null ? item.idempotencyKey().trim() : null;
            String extCallId = (item != null && item.call() != null) ? item.call().externalCallId() : null;

            Map<String, String> fieldErrors = validateBulkItem(item);
            if (!fieldErrors.isEmpty()) {
                validationFailed++;
                results.add(new BulkIngestResponse.ItemResult(
                        i, key, extCallId, BulkIngestResponse.ItemOutcome.VALIDATION_FAILED,
                        null, null, "VALIDATION_FAILED", "Bulk item failed validation constraints", fieldErrors
                ));
                continue;
            }

            try {
                IngestCallResponse single = ingestSingle(client, key, item.call());
                BulkIngestResponse.ItemOutcome outcome = switch (single.idempotencyStatus()) {
                    case CREATED -> {
                        created++;
                        yield BulkIngestResponse.ItemOutcome.CREATED;
                    }
                    case REPLAYED -> {
                        replayed++;
                        yield BulkIngestResponse.ItemOutcome.REPLAYED;
                    }
                    case DUPLICATE_EXTERNAL_CALL_ID -> {
                        replayed++;
                        yield BulkIngestResponse.ItemOutcome.DUPLICATE_EXTERNAL_CALL_ID;
                    }
                };
                results.add(new BulkIngestResponse.ItemResult(
                        i, key, single.externalCallId(), outcome,
                        single.callId(), single.status(), null, null, null
                ));
            } catch (ApiException ex) {
                if (ex.getStatus() == HttpStatus.CONFLICT) {
                    conflicts++;
                    results.add(new BulkIngestResponse.ItemResult(
                            i, key, extCallId, BulkIngestResponse.ItemOutcome.CONFLICT,
                            null, null, ex.getErrorCode(), ex.getMessage(), null
                    ));
                } else {
                    validationFailed++;
                    results.add(new BulkIngestResponse.ItemResult(
                            i, key, extCallId, BulkIngestResponse.ItemOutcome.VALIDATION_FAILED,
                            null, null, ex.getErrorCode(), ex.getMessage(), null
                    ));
                }
            }
        }

        return new BulkIngestResponse(
                bulkRequest.items().size(),
                created,
                replayed,
                conflicts,
                validationFailed,
                results
        );
    }

    private Optional<IngestCallResponse> resolveExisting(
            IngestionClientPrincipal client,
            String idempotencyKey,
            CallPayloadCanonicalizer.NormalizedCall normalized
    ) {
        Optional<AuditCallEntity> byClientKey = callRepository
                .findByIngestionClientIdAndIdempotencyKey(client.clientId(), idempotencyKey);
        if (byClientKey.isPresent()) {
            AuditCallEntity existing = byClientKey.get();
            if (!existing.getPayloadSha256().equals(normalized.payloadSha256())) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "IDEMPOTENCY_KEY_PAYLOAD_MISMATCH",
                        "Idempotency-Key was already used by this client with a different call payload"
                );
            }
            return Optional.of(toResponse(existing, IdempotencyStatus.REPLAYED));
        }

        Optional<AuditCallEntity> byExternalCall = callRepository
                .findByTenantIdAndSourceSystemAndExternalCallId(
                        client.tenantId(), client.sourceSystem(), normalized.externalCallId()
                );
        if (byExternalCall.isPresent()) {
            AuditCallEntity existing = byExternalCall.get();
            boolean sameClientAndKey = existing.getIngestionClientId().equals(client.clientId())
                    && existing.getIdempotencyKey().equals(idempotencyKey);
            if (!existing.getPayloadSha256().equals(normalized.payloadSha256())) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        sameClientAndKey ? "IDEMPOTENCY_KEY_PAYLOAD_MISMATCH" : "EXTERNAL_CALL_ID_CONFLICT",
                        sameClientAndKey
                                ? "Idempotency-Key was already used by this client with a different call payload"
                                : "externalCallId already exists for this tenant and source system with a different payload"
                );
            }
            return Optional.of(toResponse(
                    existing,
                    sameClientAndKey ? IdempotencyStatus.REPLAYED : IdempotencyStatus.DUPLICATE_EXTERNAL_CALL_ID
            ));
        }

        return Optional.empty();
    }

    private String validateIdempotencyKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "MISSING_IDEMPOTENCY_KEY",
                    "Idempotency-Key is required and must not be blank"
            );
        }
        String trimmed = rawKey.trim();
        if (trimmed.length() > 200) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key must be at most 200 characters"
            );
        }
        return trimmed;
    }

    private void validateBusinessRules(IngestCallRequest request) {
        if (request.callStartedAt() != null && request.callEndedAt() != null
                && request.callEndedAt().isBefore(request.callStartedAt())) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_CALL_TIME_RANGE",
                    "callEndedAt must not be before callStartedAt"
            );
        }
    }

    private Map<String, String> validateBulkItem(BulkIngestRequest.BulkIngestItem item) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (item == null) {
            errors.put("item", "Bulk item must not be null");
            return errors;
        }
        if (item.idempotencyKey() == null || item.idempotencyKey().isBlank()) {
            errors.put("idempotencyKey", "idempotencyKey is required");
        } else if (item.idempotencyKey().trim().length() > 200) {
            errors.put("idempotencyKey", "idempotencyKey must be at most 200 characters");
        }
        if (item.call() == null) {
            errors.put("call", "call payload is required");
            return errors;
        }
        Set<ConstraintViolation<IngestCallRequest>> violations = validator.validate(item.call());
        for (ConstraintViolation<IngestCallRequest> v : violations) {
            errors.putIfAbsent("call." + v.getPropertyPath(), v.getMessage());
        }
        if (item.call().callStartedAt() != null && item.call().callEndedAt() != null
                && item.call().callEndedAt().isBefore(item.call().callStartedAt())) {
            errors.put("call.callEndedAt", "callEndedAt must not be before callStartedAt");
        }
        return errors;
    }

    private IngestCallResponse toResponse(AuditCallEntity call, IdempotencyStatus status) {
        return new IngestCallResponse(
                call.getId(),
                call.getExternalCallId(),
                call.getStatus(),
                call.getComplianceOutcome(),
                status,
                call.getIngestedAt()
        );
    }
}

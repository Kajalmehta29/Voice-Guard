package com.voiceguard.ingestion;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.voiceguard.common.Sha256Util;
import com.voiceguard.ingestion.dto.IngestCallRequest;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Normalizes call payloads and computes a deterministic canonical SHA-256 hash
 * used to distinguish identical idempotent replays (200) from payload mismatches (409).
 */
@Component
public class CallPayloadCanonicalizer {

    private final ObjectMapper canonicalMapper;
    private final CallMetadataSanitizer metadataSanitizer;

    public CallPayloadCanonicalizer(ObjectMapper objectMapper, CallMetadataSanitizer metadataSanitizer) {
        this.canonicalMapper = objectMapper.copy()
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
                .configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false);
        this.metadataSanitizer = metadataSanitizer;
    }

    public NormalizedCall normalizeAndHash(IngestCallRequest request) {
        String externalCallId = request.externalCallId().trim();
        String agentId = request.agentId().trim();
        String agentName = (request.agentName() != null && !request.agentName().isBlank())
                ? request.agentName().trim()
                : agentId;
        String agentDomain = (request.agentDomain() != null && !request.agentDomain().isBlank())
                ? request.agentDomain().trim()
                : "BFSI_LENDING";
        String agentModelVersion = (request.agentModelVersion() != null && !request.agentModelVersion().isBlank())
                ? request.agentModelVersion().trim()
                : null;
        String channel = (request.channel() != null && !request.channel().isBlank())
                ? request.channel().trim().toUpperCase()
                : "VOICE";

        CallMetadataSanitizer.ValidatedMetadata validatedMetadata =
                metadataSanitizer.validateAndSanitize(request.metadata());

        List<NormalizedTurn> normalizedTurns = new ArrayList<>(request.turns().size());
        for (int i = 0; i < request.turns().size(); i++) {
            IngestCallRequest.TurnInput turn = request.turns().get(i);
            String cleanedText = normalizeTurnText(turn.text());
            normalizedTurns.add(new NormalizedTurn(i, turn.speaker(), cleanedText, turn.timestampMs()));
        }

        Map<String, Object> canonicalDoc = new LinkedHashMap<>();
        canonicalDoc.put("externalCallId", externalCallId);
        canonicalDoc.put("agentId", agentId);
        canonicalDoc.put("channel", channel);
        canonicalDoc.put("callStartedAt", request.callStartedAt());
        canonicalDoc.put("callEndedAt", request.callEndedAt());
        canonicalDoc.put("metadata", validatedMetadata.normalizedForHash());
        canonicalDoc.put("turns", normalizedTurns);

        String canonicalJson;
        try {
            canonicalJson = canonicalMapper.writeValueAsString(canonicalDoc);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to canonicalize call payload", e);
        }

        String sha256 = Sha256Util.sha256Hex(canonicalJson);
        return new NormalizedCall(
                externalCallId,
                agentId,
                agentName,
                agentDomain,
                agentModelVersion,
                channel,
                request.callStartedAt(),
                request.callEndedAt(),
                validatedMetadata.redactedForStorage(),
                normalizedTurns,
                sha256
        );
    }

    public static String normalizeTurnText(String text) {
        String normalizedNewlines = text.replace("\r\n", "\n").replace('\r', '\n');
        return normalizedNewlines.trim().replaceAll("[ \\t]+", " ");
    }

    public record NormalizedTurn(
            int turnIndex,
            Speaker speaker,
            String text,
            Long timestampMs
    ) {
    }

    public record NormalizedCall(
            String externalCallId,
            String externalAgentId,
            String agentName,
            String agentDomain,
            String agentModelVersion,
            String channel,
            Instant callStartedAt,
            Instant callEndedAt,
            Map<String, Object> redactedMetadata,
            List<NormalizedTurn> turns,
            String payloadSha256
    ) {
    }
}

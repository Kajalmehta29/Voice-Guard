package com.voiceguard.ingestion;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.common.ApiException;
import com.voiceguard.policy.redaction.PiiRedactor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Enforces an explicit allowlist schema, nesting depth limit, value length bounds,
 * aggregate byte ceiling, and PII redaction for call metadata.
 *
 * <p>Never echoes rejected metadata values in error messages to prevent PII leakage.
 */
@Component
public class CallMetadataSanitizer {

    public static final int MAX_ENTRIES = 12;
    public static final int MAX_STRING_LENGTH = 128;
    public static final int MAX_TAG_ITEMS = 10;
    public static final int MAX_TAG_LENGTH = 64;
    public static final int MAX_SERIALIZED_BYTES = 2048;

    /**
     * Safe structural routing fields visible to all dashboard roles (including AUDITOR),
     * always redacted before persistence and exposure.
     */
    public static final Set<String> AUDITOR_SAFE_KEYS = Set.of(
            "region",
            "language",
            "productType",
            "direction",
            "queueName",
            "batch",
            "sourceVersion",
            "environment"
    );

    /**
     * Operational fields permitted at ingestion (still redacted before persistence),
     * restricted to REVIEWER and ADMIN in call-detail responses.
     */
    public static final Set<String> RESTRICTED_OPERATIONAL_KEYS = Set.of(
            "campaign",
            "callDisposition",
            "ivrPath",
            "tags"
    );

    public static final Set<String> PERMITTED_KEYS;

    static {
        var all = new java.util.HashSet<>(AUDITOR_SAFE_KEYS);
        all.addAll(RESTRICTED_OPERATIONAL_KEYS);
        PERMITTED_KEYS = Collections.unmodifiableSet(all);
    }

    private final PiiRedactor piiRedactor;
    private final ObjectMapper objectMapper;

    public CallMetadataSanitizer(PiiRedactor piiRedactor, ObjectMapper objectMapper) {
        this.piiRedactor = piiRedactor;
        this.objectMapper = objectMapper;
    }

    /**
     * Validates metadata against the explicit allowlist, depth/type/length/size rules,
     * and returns a normalized map (for canonical payload hashing) plus a PII-redacted
     * copy safe for persistence in PostgreSQL.
     */
    public ValidatedMetadata validateAndSanitize(Map<String, Object> rawMetadata) {
        if (rawMetadata == null || rawMetadata.isEmpty()) {
            return new ValidatedMetadata(Map.of(), Map.of());
        }

        if (rawMetadata.size() > MAX_ENTRIES) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "METADATA_TOO_MANY_KEYS",
                    "metadata cannot exceed " + MAX_ENTRIES + " permitted entries"
            );
        }

        Map<String, Object> normalized = new TreeMap<>();
        Map<String, Object> redacted = new TreeMap<>();

        for (Map.Entry<String, Object> entry : rawMetadata.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank() || !PERMITTED_KEYS.contains(key)) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_METADATA_FIELD",
                        "Metadata key is not permitted by schema: '" + safeKeyLabel(key) + "'"
                );
            }

            Object value = entry.getValue();
            if (value == null) {
                continue;
            }

            if ("tags".equals(key)) {
                List<String> normTags = validateAndNormalizeTags(value);
                List<String> redactedTags = normTags.stream()
                        .map(this::redactValue)
                        .toList();
                normalized.put(key, normTags);
                redacted.put(key, redactedTags);
            } else {
                Object normScalar = validateScalar(key, value);
                normalized.put(key, normScalar);
                redacted.put(key, normScalar instanceof String s ? redactValue(s) : normScalar);
            }
        }

        enforceSerializedByteLimit(normalized);
        enforceSerializedByteLimit(redacted);

        return new ValidatedMetadata(
                Collections.unmodifiableMap(normalized),
                Collections.unmodifiableMap(redacted)
        );
    }

    /**
     * Filters and defensively re-redacts persisted metadata according to the viewer's RBAC level.
     */
    public Map<String, Object> filterForViewer(Map<String, Object> persistedMetadata, boolean privilegedViewer) {
        if (persistedMetadata == null || persistedMetadata.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> result = new TreeMap<>();
        for (Map.Entry<String, Object> entry : persistedMetadata.entrySet()) {
            String key = entry.getKey();
            if (!PERMITTED_KEYS.contains(key)) {
                continue;
            }
            if (!privilegedViewer && !AUDITOR_SAFE_KEYS.contains(key)) {
                continue;
            }
            Object value = entry.getValue();
            if (value instanceof String s) {
                result.put(key, redactValue(s));
            } else if (value instanceof List<?> list) {
                result.put(key, list.stream()
                        .map(item -> item instanceof String s ? redactValue(s) : String.valueOf(item))
                        .toList());
            } else if (value instanceof Number || value instanceof Boolean) {
                result.put(key, value);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private Object validateScalar(String key, Object value) {
        if (value instanceof Map<?, ?> || value instanceof List<?>) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_METADATA_DEPTH",
                    "Nested objects or arrays are not permitted for metadata key: '" + key + "'"
            );
        }
        if (value instanceof String s) {
            String trimmed = s.trim();
            if (trimmed.length() > MAX_STRING_LENGTH) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "METADATA_VALUE_TOO_LONG",
                        "Metadata value for key '" + key + "' exceeds maximum length of " + MAX_STRING_LENGTH + " characters"
                );
            }
            return trimmed;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value;
        }
        throw new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "INVALID_METADATA_TYPE",
                "Unsupported value type for metadata key: '" + key + "'"
        );
    }

    private List<String> validateAndNormalizeTags(Object value) {
        if (!(value instanceof List<?> rawList)) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_METADATA_TYPE",
                    "Metadata key 'tags' must be an array of strings"
            );
        }
        if (rawList.size() > MAX_TAG_ITEMS) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "METADATA_TOO_MANY_TAGS",
                    "Metadata 'tags' cannot exceed " + MAX_TAG_ITEMS + " items"
            );
        }
        List<String> cleaned = new ArrayList<>(rawList.size());
        for (Object item : rawList) {
            if (!(item instanceof String s)) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_METADATA_DEPTH",
                        "Metadata 'tags' must contain flat string values only"
                );
            }
            String trimmed = s.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.length() > MAX_TAG_LENGTH) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "METADATA_VALUE_TOO_LONG",
                        "Each tag in metadata 'tags' must be at most " + MAX_TAG_LENGTH + " characters"
                );
            }
            cleaned.add(trimmed);
        }
        return cleaned;
    }

    private String redactValue(String value) {
        String redacted = piiRedactor.redact(value);
        return redacted != null ? redacted : "";
    }

    private void enforceSerializedByteLimit(Map<String, Object> metadata) {
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(metadata);
            if (bytes.length > MAX_SERIALIZED_BYTES) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "METADATA_TOO_LARGE",
                        "Serialized metadata exceeds maximum allowed size of " + MAX_SERIALIZED_BYTES + " bytes"
                );
            }
        } catch (JsonProcessingException e) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_METADATA_SCHEMA",
                    "Metadata could not be serialized cleanly"
            );
        }
    }

    private String safeKeyLabel(String key) {
        if (key == null) {
            return "null";
        }
        String clean = key.replaceAll("[^A-Za-z0-9_\\-]", "");
        return clean.length() > 40 ? clean.substring(0, 40) : clean;
    }

    public record ValidatedMetadata(
            Map<String, Object> normalizedForHash,
            Map<String, Object> redactedForStorage
    ) {
    }
}

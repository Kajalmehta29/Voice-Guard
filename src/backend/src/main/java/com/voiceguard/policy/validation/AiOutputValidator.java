package com.voiceguard.policy.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.ingestion.Speaker;
import com.voiceguard.policy.deterministic.CandidateFinding;
import com.voiceguard.policy.deterministic.DetectionSource;
import com.voiceguard.policy.deterministic.EvidenceType;
import com.voiceguard.policy.registry.PolicyBundleSnapshot;
import com.voiceguard.policy.registry.PolicySeverity;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Strictly validates raw LLM JSON responses against schemas/llm-audit-response.schema.json
 * and runs every proposed AI finding through {@link EvidenceValidator} so hallucinated
 * policies, fabricated quotes, severity downgrades, or speaker misattributions are rejected.
 */
@Component
public class AiOutputValidator {

    private final ObjectMapper objectMapper;
    private final EvidenceValidator evidenceValidator;
    private final JsonSchema schema;

    public AiOutputValidator(ObjectMapper objectMapper, EvidenceValidator evidenceValidator) {
        this.objectMapper = objectMapper;
        this.evidenceValidator = evidenceValidator;
        this.schema = loadSchema();
    }

    public AiValidationResult validate(
            UUID callId,
            String rawJsonOutput,
            List<CallTurnEntity> turns,
            PolicyBundleSnapshot policyBundle
    ) {
        if (rawJsonOutput == null || rawJsonOutput.isBlank()) {
            return AiValidationResult.invalid(List.of("AI output is empty or null"), null);
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(rawJsonOutput);
        } catch (Exception ex) {
            return AiValidationResult.invalid(List.of("AI output is not valid JSON"), null);
        }

        Set<ValidationMessage> schemaErrors = schema.validate(root);
        if (!schemaErrors.isEmpty()) {
            List<String> msgs = schemaErrors.stream()
                    .map(ValidationMessage::getMessage)
                    .sorted()
                    .toList();
            return AiValidationResult.invalid(msgs, root);
        }

        List<CandidateFinding> candidates = new ArrayList<>();
        JsonNode findingsNode = root.get("findings");
        if (findingsNode != null && findingsNode.isArray()) {
            for (JsonNode item : findingsNode) {
                BigDecimal rawScore = null;
                JsonNode scoreNode = item.get("rawModelScore");
                if (scoreNode != null && scoreNode.isNumber()) {
                    rawScore = scoreNode.decimalValue().setScale(4, RoundingMode.HALF_UP);
                }
                candidates.add(new CandidateFinding(
                        item.get("policyCode").asText(),
                        DetectionSource.AI_CONTEXTUAL,
                        PolicySeverity.valueOf(item.get("severity").asText()),
                        EvidenceType.valueOf(item.get("evidenceType").asText()),
                        item.get("summary").asText(),
                        item.get("explanation").asText(),
                        rawScore,
                        item.get("evidenceTurnIndex").asInt(),
                        Speaker.valueOf(item.get("evidenceSpeaker").asText()),
                        null,
                        null,
                        item.get("evidenceQuote").asText()
                ));
            }
        }

        EvidenceValidator.ValidationOutcome outcome =
                evidenceValidator.validateAll(callId, turns, policyBundle, candidates);
        if (outcome.hasErrors()) {
            return new AiValidationResult(false, outcome.validFindings(), outcome.errors(), root);
        }
        return new AiValidationResult(true, outcome.validFindings(), List.of(), root);
    }

    private JsonSchema loadSchema() {
        try (InputStream is = new ClassPathResource("schemas/llm-audit-response.schema.json").getInputStream()) {
            JsonSchemaFactory factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
            return factory.getSchema(is);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load LLM audit JSON schema", ex);
        }
    }

    public record AiValidationResult(
            boolean valid,
            List<ValidatedFinding> validFindings,
            List<String> validationErrors,
            JsonNode parsedJson
    ) {
        public static AiValidationResult invalid(List<String> errors, JsonNode parsedJson) {
            return new AiValidationResult(false, List.of(), errors, parsedJson);
        }
    }
}

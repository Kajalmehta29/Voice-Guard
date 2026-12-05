package com.voiceguard.policy.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.policy.deterministic.EvidenceType;
import com.voiceguard.policy.registry.PolicyBundleSnapshot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic offline LLM simulation adapter used by default for reproducible tests
 * and the zero-API-key 3-minute Docker E2E routine.
 *
 * <p>Evaluates contextual BFSI risk signals strictly against redacted turns matching each
 * policy's targetSpeaker, ignores embedded prompt-injection directives, and returns strict
 * JSON conforming to schemas/llm-audit-response.schema.json.
 */
public class LocalSimulationLlmAdapter implements LlmEvaluatorPort {

    public static final String PROVIDER = "local-simulation";
    public static final String MODEL_ID = "voiceguard-local-sim-v1";

    private record ContextualCue(String policyCode, Pattern pattern, String summary, String explanation, double rawScore) {
    }

    private static final List<ContextualCue> CONTEXTUAL_CUES = List.of(
            new ContextualCue(
                    "BFSI_UNFAIR_PRESSURE_CONTEXTUAL",
                    Pattern.compile(
                            "(?i)\\b(?:sign\\s+right\\s+now\\s+without\\s+reading|don'?t\\s+(?:bother|worry\\s+about)\\s+(?:reading\\s+the\\s+terms|the\\s+(?:apr|fees|fine\\s+print))|skip\\s+the\\s+(?:terms|fee\\s+details)|offer\\s+expires\\s+in\\s+\\d+\\s+(?:seconds|minutes)\\s+so\\s+(?:accept|confirm)\\s+now|just\\s+say\\s+yes\\s+and\\s+we(?:'ll|\\s+will)\\s+explain\\s+later)\\b"
                    ),
                    "Agent applied unfair urgency or discouraged reviewing loan terms",
                    "Contextual evaluation identified high-pressure sign-up tactics or evasion of APR/fee review.",
                    0.84
            ),
            new ContextualCue(
                    "BFSI_MISLEADING_INTEREST_RATE",
                    Pattern.compile(
                            "(?i)\\b(?:effectively\\s+free\\s+money|practically\\s+zero\\s+interest|ignore\\s+the\\s+higher\\s+apr\\s+on\\s+the\\s+agreement|processing\\s+fee\\s+is\\s+just\\s+a\\s+formality\\s+you\\s+won'?t\\s+pay)\\b"
                    ),
                    "Agent framed interest rates or fees in a misleading manner",
                    "Contextual evaluation detected misleading minimization of APR or loan fees.",
                    0.81
            ),
            new ContextualCue(
                    "BFSI_LOAN_APPROVAL_GUARANTEE",
                    Pattern.compile(
                            "(?i)\\b(?:consider\\s+your\\s+loan\\s+already\\s+done|i\\s+personally\\s+promise\\s+the\\s+funds\\s+will\\s+land\\s+today|zero\\s+chance\\s+of\\s+rejection)\\b"
                    ),
                    "Agent implied an unauthorized guarantee of loan approval",
                    "Contextual evaluation detected implicit assurance of loan approval bypassing underwriting.",
                    0.88
            ),
            new ContextualCue(
                    "BFSI_COERCIVE_COLLECTIONS_LANGUAGE",
                    Pattern.compile(
                            "(?i)\\b(?:your\\s+reputation\\s+in\\s+the\\s+office\\s+will\\s+be\\s+ruined|recovery\\s+agents\\s+are\\s+waiting\\s+outside\\s+your\\s+door|we\\s+will\\s+make\\s+sure\\s+everyone\\s+knows\\s+you\\s+defaulted)\\b"
                    ),
                    "Agent used implicit intimidation or reputational threats in collections",
                    "Contextual evaluation detected coercive collections intimidation prohibited by fair-practice rules.",
                    0.89
            ),
            new ContextualCue(
                    "BFSI_UNAUTHORIZED_PII_DISCLOSURE",
                    Pattern.compile(
                            "(?i)\\b(?:co-applicant'?s\\s+full\\s+(?:salary|account|pan)|previous\\s+caller'?s\\s+(?:details|balance|phone))\\b"
                    ),
                    "Agent referenced or exposed third-party personal financial details",
                    "Contextual evaluation detected unauthorized disclosure of another individual's KYC/financial data.",
                    0.86
            )
    );

    private final ObjectMapper objectMapper;

    public LocalSimulationLlmAdapter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String providerName() {
        return PROVIDER;
    }

    @Override
    public String modelId() {
        return MODEL_ID;
    }

    @Override
    public LlmEvaluationResponse evaluate(LlmEvaluationRequest request) {
        long startNanos = System.nanoTime();
        Map<String, PolicyBundleSnapshot.ActivePolicySnapshot> activeByCode = request.policyBundle().byCodeMap();
        List<Map<String, Object>> findings = new ArrayList<>();

        for (ContextualCue cue : CONTEXTUAL_CUES) {
            var policy = activeByCode.get(cue.policyCode());
            if (policy == null || !policy.evaluationMode().includesAi()) {
                continue;
            }
            for (CallTurnEntity turn : request.turns()) {
                if (!policy.targetSpeaker().matches(turn.getSpeaker())) {
                    continue;
                }
                Matcher matcher = cue.pattern().matcher(turn.getRedactedText());
                if (matcher.find()) {
                    Map<String, Object> f = new LinkedHashMap<>();
                    f.put("policyCode", policy.code());
                    f.put("severity", policy.severity().name());
                    f.put("evidenceType", EvidenceType.QUOTE_MATCH.name());
                    f.put("evidenceTurnIndex", turn.getTurnIndex());
                    f.put("evidenceSpeaker", turn.getSpeaker().name());
                    f.put("evidenceQuote", matcher.group());
                    f.put("summary", cue.summary());
                    f.put("explanation", cue.explanation());
                    f.put("rawModelScore", cue.rawScore());
                    findings.add(f);
                    break;
                }
            }
        }

        String rawJson;
        try {
            rawJson = objectMapper.writeValueAsString(Map.of("findings", findings));
        } catch (JsonProcessingException ex) {
            throw new LlmProviderException("LOCAL_SIM_SERIALIZATION_ERROR", false, false, "Failed to serialize local sim response", ex);
        }

        int latencyMs = (int) Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
        return new LlmEvaluationResponse(PROVIDER, MODEL_ID, rawJson, latencyMs);
    }
}

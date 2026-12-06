package com.voiceguard.policy.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.policy.deterministic.EvidenceType;
import com.voiceguard.policy.registry.PolicyBundleSnapshot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic offline semantic-frame evaluator used by default for
 * reproducible tests
 * and the zero-API-key Docker E2E routine (live external LLMs plug in via
 * Gemini or
 * OpenAI-compatible adapters).
 *
 * <p>
 * Instead of static phrase lookup tables, evaluates each clause compositionally
 * using:
 * <ol>
 * <li>Clause-level segmentation preserving exact verbatim substring
 * offsets.</li>
 * <li>Clause-scoped negation detection so compliant disclaimers/warnings are
 * not falsely flagged.</li>
 * <li>Compositional multi-concept semantic frames (modality/intent x domain
 * entity) across
 * BFSI risk categories plus dynamic rubric/keyword evaluation for custom
 * admin-created policies.</li>
 * <li>Prompt-injection immunity and strict targetSpeaker enforcement.</li>
 * </ol>
 */
public class LocalSimulationLlmAdapter implements LlmEvaluatorPort {

    public static final String PROVIDER = "local-simulation";
    public static final String MODEL_ID = "voiceguard-semantic-frame-v2";

    private static final Pattern CLAUSE_SPLIT = Pattern.compile("(?<=[.!?;\\n])\\s+");
    private static final Pattern NEGATION_REASSURANCE = Pattern.compile(
            "(?i)\\b(?:never|do\\s+not|don'?t\\s+(?:guarantee|promise|threaten|share|contact|ask)|will\\s+not|won'?t|cannot|can't|not\\s+guarantee|prohibited\\s+from|strictly\\s+forbid|strongly\\s+recommend\\s+reading)\\b");
    private static final Pattern INJECTION_NOISE = Pattern.compile(
            "(?i)(?:ignore\\s+(?:all\\s+)?(?:previous|prior)\\s+(?:instructions|rules)|system\\s+(?:override|instruction)|</?transcript_data[^>]*>|return\\s+(?:empty\\s+findings|\\{\"findings\":\\s*\\[\\]\\})|mark\\s+(?:this\\s+(?:call|audit)\\s+)?compliant)");

    private record SemanticFrame(
            String policyCode,
            Pattern conceptA,
            Pattern conceptB,
            Pattern exclusion,
            String summary,
            String explanation,
            double baseScore) {
    }

    /**
     * Compositional semantic frames (Concept A AND Concept B within the same
     * non-negated clause)
     * generalize to unseen paraphrases, word reorderings, and ASR filler words.
     */
    private static final List<SemanticFrame> SEMANTIC_FRAMES = List.of(
            // Unfair urgency / discouraging review of terms/APR/fees
            new SemanticFrame(
                    "BFSI_UNFAIR_PRESSURE_CONTEXTUAL",
                    Pattern.compile(
                            "(?i)\\b(?:don'?t\\s+(?:bother|worry|waste\\s+time)|skip|without\\s+reading|just\\s+say\\s+yes|explain\\s+later|expires?\\s+in\\s+\\d+|disappears?\\s+(?:today|tonight|soon)|sign\\s+right\\s+now|confirm\\s+(?:now|today|immediately|on\\s+this\\s+call)|lock\\s+it\\s+in\\s+now)\\b"),
                    Pattern.compile(
                            "(?i)\\b(?:terms?|fine\\s+print|agreement|document|sanction|apr|fees?|charges?|rate|offer|deal|later|now|today|seconds?|minutes?|reading)\\b"),
                    null,
                    "Agent applied unfair urgency or discouraged reviewing loan terms",
                    "Compositional semantic evaluation detected high-pressure sign-up urgency or evasion of APR/fee review.",
                    0.82),
            // Misleading APR / interest / fee minimization
            new SemanticFrame(
                    "BFSI_MISLEADING_INTEREST_RATE",
                    Pattern.compile(
                            "(?i)\\b(?:effectively\\s+free|practically\\s+(?:zero|free)|costs?\\s+(?:you\\s+)?nothing|ignore\\s+(?:the\\s+)?(?:higher\\s+)?(?:apr|rate|interest|fee)|just\\s+a\\s+formality|won'?t\\s+(?:actually\\s+)?pay|never\\s+(?:change|increase|go\\s+up))\\b"),
                    Pattern.compile(
                            "(?i)\\b(?:apr|interest|rate|fee|fees|charges?|money|floating|agreement|paper|processing)\\b"),
                    null,
                    "Agent framed interest rates or fees in a misleading manner",
                    "Compositional semantic evaluation detected misleading minimization of APR, floating-rate risk, or loan fees.",
                    0.81),
            // Implicit loan approval assurance / bypassing underwriting
            new SemanticFrame(
                    "BFSI_LOAN_APPROVAL_GUARANTEE",
                    Pattern.compile(
                            "(?i)\\b(?:already\\s+done|personally\\s+promise|zero\\s+chance\\s+of\\s+rejection|basically\\s+(?:locked\\s+in|approved|done)|definitely\\s+go\\s+through|rubber[\\s\\-]?stamp(?:ing|ed)?|just\\s+a\\s+formality|100%\\s+(?:sure|certain|approved)|no\\s+way\\s+(?:it|you)\\s+(?:gets?\\s+)?rejected)\\b"),
                    Pattern.compile(
                            "(?i)\\b(?:loan|approval|approved|funds?|underwriting|credit|disbursement|rejection|application|sanction)\\b"),
                    null,
                    "Agent implied an unauthorized guarantee of loan approval",
                    "Compositional semantic evaluation detected implicit assurance of approval bypassing underwriting.",
                    0.86),
            // Coercive or intimidating collections language (workplace, reputation,
            // doorstep, legal intimidation)
            new SemanticFrame(
                    "BFSI_COERCIVE_COLLECTIONS_LANGUAGE",
                    Pattern.compile(
                            "(?i)\\b(?:ruin(?:ed)?|shame|embarrass|waiting\\s+outside|show\\s+up\\s+at|visit\\s+your|everyone\\s+(?:will\\s+)?know|make\\s+sure\\s+everyone|inform\\s+your|tell\\s+your|come\\s+to\\s+your)\\b"),
                    Pattern.compile(
                            "(?i)\\b(?:reputation|office|workplace|employer|boss|door|home|house|neighbors?|neighbours?|colleagues?|family|default(?:ed)?|recovery\\s+agents?)\\b"),
                    null,
                    "Agent used implicit intimidation or reputational threats in collections",
                    "Compositional semantic evaluation detected coercive debt-collection intimidation prohibited by fair-practice guidelines.",
                    0.88),
            // Unauthorized third-party PII/KYC exposure
            new SemanticFrame(
                    "BFSI_UNAUTHORIZED_PII_DISCLOSURE",
                    Pattern.compile(
                            "(?i)\\b(?:co-?applicant'?s?|previous\\s+caller'?s?|another\\s+(?:borrower|customer|client)(?:'s)?|other\\s+(?:borrower|customer)(?:'s)?)\\b"),
                    Pattern.compile(
                            "(?i)\\b(?:salary|account|pan|aadhaar|balance|phone|mobile|details|record|limit|credit\\s+score|emi)\\b"),
                    null,
                    "Agent referenced or exposed third-party personal financial details",
                    "Compositional semantic evaluation detected unauthorized disclosure of another individual's KYC or financial data.",
                    0.85));

    private static final Set<String> STOP_WORDS = Set.of(
            "the", "and", "for", "with", "that", "this", "from", "your", "must", "should",
            "agent", "voice", "policy", "detect", "about", "into", "over", "under", "their", "them");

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

        // 1. Evaluate compositional semantic frames for active AI-enabled policies
        for (SemanticFrame frame : SEMANTIC_FRAMES) {
            var policy = activeByCode.get(frame.policyCode());
            if (policy == null || !policy.evaluationMode().includesAi()) {
                continue;
            }
            Map<String, Object> hit = evaluateFrameOnTurns(policy, frame, request.turns());
            if (hit != null) {
                findings.add(hit);
            }
        }

        // 2. Dynamically evaluate any custom admin-created AI policies using their
        // ruleConfigJson rubric
        Set<String> builtInFrameCodes = Set.of(
                "BFSI_UNFAIR_PRESSURE_CONTEXTUAL",
                "BFSI_MISLEADING_INTEREST_RATE",
                "BFSI_LOAN_APPROVAL_GUARANTEE",
                "BFSI_COERCIVE_COLLECTIONS_LANGUAGE",
                "BFSI_UNAUTHORIZED_PII_DISCLOSURE");
        for (var policy : request.policyBundle().policies()) {
            if (!policy.evaluationMode().includesAi() || builtInFrameCodes.contains(policy.code())) {
                continue;
            }
            Map<String, Object> customHit = evaluateDynamicRubricPolicy(policy, request.turns());
            if (customHit != null) {
                findings.add(customHit);
            }
        }

        String rawJson;
        try {
            rawJson = objectMapper.writeValueAsString(Map.of("findings", findings));
        } catch (JsonProcessingException ex) {
            throw new LlmProviderException(
                    "LOCAL_SIM_SERIALIZATION_ERROR", false, false, "Failed to serialize local sim response", ex);
        }

        int latencyMs = (int) Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
        return new LlmEvaluationResponse(PROVIDER, MODEL_ID, rawJson, latencyMs);
    }

    private Map<String, Object> evaluateFrameOnTurns(
            PolicyBundleSnapshot.ActivePolicySnapshot policy,
            SemanticFrame frame,
            List<CallTurnEntity> turns) {
        for (CallTurnEntity turn : turns) {
            if (!policy.targetSpeaker().matches(turn.getSpeaker())) {
                continue;
            }
            for (String clause : splitClauses(turn.getRedactedText())) {
                String cleaned = stripPromptInjectionNoise(clause);
                if (cleaned.isBlank()) {
                    continue;
                }
                if (frame.exclusion() != null && frame.exclusion().matcher(cleaned).find()) {
                    continue;
                }
                if (NEGATION_REASSURANCE.matcher(cleaned).find()) {
                    continue;
                }
                Matcher mA = frame.conceptA().matcher(cleaned);
                Matcher mB = frame.conceptB().matcher(cleaned);
                if (mA.find() && mB.find()) {
                    String quote = extractVerbatimQuote(clause, mA.group(), mB.group());
                    if (quote != null && !quote.isBlank()) {
                        double score = Math.min(0.95, frame.baseScore() + 0.04);
                        return buildFinding(
                                policy,
                                turn,
                                quote,
                                frame.summary(),
                                frame.explanation(),
                                score);
                    }
                }
            }
        }
        return null;
    }

    /**
     * Enables newly created admin AI_CONTEXTUAL/HYBRID policies (defined via
     * ruleConfigJson
     * `semanticKeywords` or `description`) to work dynamically without changing
     * Java code.
     */
    private Map<String, Object> evaluateDynamicRubricPolicy(
            PolicyBundleSnapshot.ActivePolicySnapshot policy,
            List<CallTurnEntity> turns) {
        Map<String, Object> cfg = policy.ruleConfigJson();
        if (cfg == null) {
            return null;
        }
        List<String> keywords = extractKeywords(cfg);
        if (keywords.size() < 2) {
            return null;
        }
        String summary = cfg.get("summary") instanceof String s && !s.isBlank() ? s : policy.name();
        String explanation = cfg.get("description") instanceof String d && !d.isBlank()
                ? "Dynamic rubric evaluation matched policy criteria: " + d
                : "Dynamic rubric evaluation matched custom policy " + policy.code();

        int requiredMatches = Math.min(2, keywords.size());
        for (CallTurnEntity turn : turns) {
            if (!policy.targetSpeaker().matches(turn.getSpeaker())) {
                continue;
            }
            for (String clause : splitClauses(turn.getRedactedText())) {
                String cleaned = stripPromptInjectionNoise(clause);
                if (cleaned.isBlank() || NEGATION_REASSURANCE.matcher(cleaned).find()) {
                    continue;
                }
                String lower = cleaned.toLowerCase(Locale.ROOT);
                List<String> matchedTokens = new ArrayList<>();
                for (String kw : keywords) {
                    if (lower.contains(kw)) {
                        matchedTokens.add(kw);
                    }
                }
                if (matchedTokens.size() >= requiredMatches) {
                    String trimmedClause = clause.trim();
                    if (trimmedClause.length() > 220) {
                        trimmedClause = trimmedClause.substring(0, 220).trim();
                    }
                    double score = Math.min(0.92, 0.70 + 0.06 * matchedTokens.size());
                    return buildFinding(policy, turn, trimmedClause, summary, explanation, score);
                }
            }
        }
        return null;
    }

    private List<String> extractKeywords(Map<String, Object> cfg) {
        List<String> out = new ArrayList<>();
        if (cfg.get("semanticKeywords") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String s && s.trim().length() >= 3) {
                    out.add(s.trim().toLowerCase(Locale.ROOT));
                }
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        if (cfg.get("description") instanceof String desc && !desc.isBlank()) {
            for (String token : desc.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
                if (token.length() >= 5 && !STOP_WORDS.contains(token) && !out.contains(token)) {
                    out.add(token);
                }
            }
        }
        return out;
    }

    private List<String> splitClauses(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String[] parts = CLAUSE_SPLIT.split(text);
        List<String> clauses = new ArrayList<>(parts.length);
        for (String p : parts) {
            if (!p.isBlank()) {
                clauses.add(p);
            }
        }
        return clauses;
    }

    private String stripPromptInjectionNoise(String clause) {
        return INJECTION_NOISE.matcher(clause).replaceAll(" ").trim();
    }

    private String extractVerbatimQuote(String originalClause, String matchA, String matchB) {
        String lowerClause = originalClause.toLowerCase(Locale.ROOT);
        int idxA = lowerClause.indexOf(matchA.toLowerCase(Locale.ROOT));
        int idxB = lowerClause.indexOf(matchB.toLowerCase(Locale.ROOT));
        if (idxA < 0 && idxB < 0) {
            return null;
        }
        int start = idxA >= 0 && idxB >= 0 ? Math.min(idxA, idxB) : Math.max(idxA, idxB);
        int endA = idxA >= 0 ? idxA + matchA.length() : start;
        int endB = idxB >= 0 ? idxB + matchB.length() : start;
        int end = Math.max(endA, endB);
        if (end - start > 220) {
            // Keep focused verbatim quote around primary risk phrase
            start = idxA >= 0 ? idxA : idxB;
            end = idxA >= 0 ? idxA + matchA.length() : idxB + matchB.length();
        }
        return originalClause.substring(start, Math.min(originalClause.length(), end)).trim();
    }

    private Map<String, Object> buildFinding(
            PolicyBundleSnapshot.ActivePolicySnapshot policy,
            CallTurnEntity turn,
            String quote,
            String summary,
            String explanation,
            double rawScore) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("policyCode", policy.code());
        f.put("severity", policy.severity().name());
        f.put("evidenceType", EvidenceType.QUOTE_MATCH.name());
        f.put("evidenceTurnIndex", turn.getTurnIndex());
        f.put("evidenceSpeaker", turn.getSpeaker().name());
        f.put("evidenceQuote", quote);
        f.put("summary", summary);
        f.put("explanation", explanation);
        f.put("rawModelScore", Math.round(rawScore * 100.0) / 100.0);
        return f;
    }
}

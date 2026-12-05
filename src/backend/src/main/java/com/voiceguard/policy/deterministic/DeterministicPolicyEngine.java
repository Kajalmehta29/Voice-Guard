package com.voiceguard.policy.deterministic;

import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.ingestion.Speaker;
import com.voiceguard.policy.registry.PolicyBundleSnapshot;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic Stage-1 rule evaluator that always runs unconditionally before any AI model.
 * Evaluates against redacted turn text so evidence quotes never store raw customer PII.
 */
@Component
public class DeterministicPolicyEngine {

    private static final Pattern CLAUSE_NEGATION_PATTERN = Pattern.compile(
            "(?i)\\b(?:never|do\\s+not|don'?t|will\\s+not|won'?t|cannot|can't|not\\s+to|prohibited\\s+from)\\b"
    );

    public DeterministicResult evaluate(List<CallTurnEntity> turns, PolicyBundleSnapshot bundle) {
        List<CandidateFinding> findings = new ArrayList<>();
        List<String> reviewNotes = new ArrayList<>();

        for (PolicyBundleSnapshot.ActivePolicySnapshot policy : bundle.policies()) {
            if (!policy.evaluationMode().includesDeterministic()) {
                continue;
            }
            Map<String, Object> config = policy.ruleConfigJson();
            if (config == null) {
                continue;
            }
            String ruleType = stringVal(config.get("ruleType"), "");
            switch (ruleType) {
                case "PROHIBITED_PATTERNS" -> evaluateProhibitedPatterns(policy, config, turns, findings);
                case "REQUIRED_OPENING_DISCLOSURE" -> evaluateRequiredOpeningDisclosure(policy, config, turns, findings, reviewNotes);
                default -> {
                    // Contextual-only or unknown deterministic rule type
                }
            }
        }
        return new DeterministicResult(findings, reviewNotes);
    }

    private void evaluateProhibitedPatterns(
            PolicyBundleSnapshot.ActivePolicySnapshot policy,
            Map<String, Object> config,
            List<CallTurnEntity> turns,
            List<CandidateFinding> findings
    ) {
        List<String> regexList = stringList(config.get("patterns"));
        if (regexList.isEmpty()) {
            return;
        }
        String summary = stringVal(config.get("summary"), policy.name());
        String explanation = stringVal(config.get("explanation"), "Deterministic policy rule matched: " + policy.code());

        List<Pattern> compiled = regexList.stream()
                .map(r -> Pattern.compile(r, Pattern.CASE_INSENSITIVE))
                .toList();

        boolean respectNegation = !Boolean.FALSE.equals(config.get("respectNegation"));

        for (CallTurnEntity turn : turns) {
            if (!policy.targetSpeaker().matches(turn.getSpeaker())) {
                continue;
            }
            String text = turn.getRedactedText();
            boolean matchedOnTurn = false;
            for (Pattern pattern : compiled) {
                Matcher matcher = pattern.matcher(text);
                while (matcher.find()) {
                    if (respectNegation && isNegatedInSameClause(text, matcher.start())) {
                        continue;
                    }
                    String matchedQuote = matcher.group();
                    findings.add(new CandidateFinding(
                            policy.code(),
                            DetectionSource.DETERMINISTIC,
                            policy.severity(),
                            EvidenceType.QUOTE_MATCH,
                            summary,
                            explanation,
                            null,
                            turn.getTurnIndex(),
                            turn.getSpeaker(),
                            matcher.start(),
                            matcher.end(),
                            matchedQuote
                    ));
                    // Emit at most one deterministic finding per (policy, turn) to avoid noisy duplicates on same turn
                    matchedOnTurn = true;
                    break;
                }
                if (matchedOnTurn) {
                    break;
                }
            }
        }
    }

    private boolean isNegatedInSameClause(String text, int matchStart) {
        if (matchStart <= 0) {
            return false;
        }
        int windowStart = Math.max(0, matchStart - 36);
        String prefix = text.substring(windowStart, matchStart);
        // Stop at clause punctuation or contrasting conjunctions so prior sentences cannot negate a later violation
        int lastBreak = -1;
        for (int i = prefix.length() - 1; i >= 0; i--) {
            char ch = prefix.charAt(i);
            if (ch == ',' || ch == '.' || ch == ';' || ch == '!' || ch == '?' || ch == ':' || ch == '\n') {
                lastBreak = i;
                break;
            }
        }
        String sameClausePrefix = lastBreak >= 0 ? prefix.substring(lastBreak + 1) : prefix;
        return CLAUSE_NEGATION_PATTERN.matcher(sameClausePrefix).find();
    }

    private void evaluateRequiredOpeningDisclosure(
            PolicyBundleSnapshot.ActivePolicySnapshot policy,
            Map<String, Object> config,
            List<CallTurnEntity> turns,
            List<CandidateFinding> findings,
            List<String> reviewNotes
    ) {
        List<String> requiredPatterns = stringList(config.get("requiredAnyPatterns"));
        if (requiredPatterns.isEmpty()) {
            return;
        }
        int maxOpeningTurns = intVal(config.get("maxOpeningAgentTurns"), 2);
        List<Pattern> compiled = requiredPatterns.stream()
                .map(r -> Pattern.compile(r, Pattern.CASE_INSENSITIVE))
                .toList();

        List<CallTurnEntity> openingAgentTurns = turns.stream()
                .filter(t -> t.getSpeaker() == Speaker.AGENT)
                .limit(maxOpeningTurns)
                .toList();

        if (openingAgentTurns.isEmpty()) {
            reviewNotes.add("NO_AGENT_TURNS_FOR_OMISSION_CHECK:" + policy.code());
            return;
        }

        boolean disclosurePresent = false;
        for (CallTurnEntity turn : openingAgentTurns) {
            for (Pattern pattern : compiled) {
                if (pattern.matcher(turn.getRedactedText()).find()) {
                    disclosurePresent = true;
                    break;
                }
            }
            if (disclosurePresent) {
                break;
            }
        }

        if (!disclosurePresent) {
            CallTurnEntity anchor = openingAgentTurns.getFirst();
            String quote = anchor.getRedactedText();
            if (quote.length() > 240) {
                quote = quote.substring(0, 240);
            }
            String summary = stringVal(config.get("summary"), policy.name());
            String explanation = stringVal(
                    config.get("explanation"),
                    "Required opening disclosure was absent across the first " + openingAgentTurns.size() + " agent turns."
            );

            findings.add(new CandidateFinding(
                    policy.code(),
                    DetectionSource.DETERMINISTIC,
                    policy.severity(),
                    EvidenceType.OMISSION,
                    summary,
                    explanation,
                    null,
                    anchor.getTurnIndex(),
                    anchor.getSpeaker(),
                    0,
                    quote.length(),
                    quote
            ));
        }
    }

    private List<String> stringList(Object obj) {
        if (!(obj instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof String s && !s.isBlank()) {
                out.add(s);
            }
        }
        return out;
    }

    private String stringVal(Object obj, String defaultVal) {
        return (obj instanceof String s && !s.isBlank()) ? s : defaultVal;
    }

    private int intVal(Object obj, int defaultVal) {
        if (obj instanceof Number n) {
            return Math.max(1, n.intValue());
        }
        return defaultVal;
    }

    public record DeterministicResult(
            List<CandidateFinding> findings,
            List<String> reviewNotes
    ) {
        public boolean requiresHumanReview() {
            return !reviewNotes.isEmpty();
        }
    }
}

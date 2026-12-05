package com.voiceguard.policy.validation;

import com.voiceguard.common.Sha256Util;
import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.policy.deterministic.CandidateFinding;
import com.voiceguard.policy.registry.PolicyBundleSnapshot;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Enforces deterministic evidence grounding and speaker attribution for BOTH deterministic
 * and AI-proposed findings:
 * <ul>
 *   <li>Policy code must exist in the execution's pinned {@link PolicyBundleSnapshot}.</li>
 *   <li>Severity must be valid and cannot be downgraded below the policy's configured severity.</li>
 *   <li>Turn index must exist in the call transcript.</li>
 *   <li>Cited speaker must match the actual transcript turn speaker AND the policy's targetSpeaker
 *       (preventing customer statements or prompt injections from being attributed to the agent).</li>
 *   <li>Evidence quote must be a real verbatim substring of that turn's redacted text.</li>
 *   <li>Computes a deterministic idempotency fingerprint hash.</li>
 * </ul>
 */
@Component
public class EvidenceValidator {

    public ValidationOutcome validateAll(
            UUID callId,
            List<CallTurnEntity> turns,
            PolicyBundleSnapshot policyBundle,
            List<CandidateFinding> candidates
    ) {
        Map<Integer, CallTurnEntity> turnsByIndex = new HashMap<>();
        for (CallTurnEntity turn : turns) {
            turnsByIndex.put(turn.getTurnIndex(), turn);
        }

        List<ValidatedFinding> valid = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        for (int i = 0; i < candidates.size(); i++) {
            CandidateFinding candidate = candidates.get(i);
            String prefix = "finding[" + i + "]: ";

            if (candidate == null) {
                errors.add(prefix + "candidate is null");
                continue;
            }

            var policyOpt = policyBundle.findByCode(candidate.policyCode());
            if (policyOpt.isEmpty()) {
                errors.add(prefix + "unknown or inactive policyCode '" + safeToken(candidate.policyCode()) + "'");
                continue;
            }
            var policy = policyOpt.get();

            if (candidate.severity() == null) {
                errors.add(prefix + "missing severity");
                continue;
            }
            if (!candidate.severity().isAtLeast(policy.severity())) {
                errors.add(prefix + "severity " + candidate.severity()
                        + " cannot downgrade policy floor " + policy.severity() + " for " + policy.code());
                continue;
            }

            if (candidate.evidenceType() == null) {
                errors.add(prefix + "missing evidenceType");
                continue;
            }

            CallTurnEntity turn = turnsByIndex.get(candidate.evidenceTurnIndex());
            if (turn == null) {
                errors.add(prefix + "evidenceTurnIndex " + candidate.evidenceTurnIndex() + " out of bounds");
                continue;
            }

            if (candidate.evidenceSpeaker() == null || candidate.evidenceSpeaker() != turn.getSpeaker()) {
                errors.add(prefix + "speaker mismatch at turn " + candidate.evidenceTurnIndex()
                        + " (claimed=" + candidate.evidenceSpeaker() + ", actual=" + turn.getSpeaker() + ")");
                continue;
            }

            if (!policy.targetSpeaker().matches(turn.getSpeaker())) {
                errors.add(prefix + "policy " + policy.code() + " targets " + policy.targetSpeaker()
                        + " but turn " + candidate.evidenceTurnIndex() + " was spoken by " + turn.getSpeaker());
                continue;
            }

            if (candidate.evidenceQuote() == null || candidate.evidenceQuote().isBlank()) {
                errors.add(prefix + "evidenceQuote must not be blank");
                continue;
            }

            String turnText = turn.getRedactedText();
            String quoteTrimmed = candidate.evidenceQuote().trim();
            int startOffset = findSubstringOffset(turnText, quoteTrimmed);
            if (startOffset < 0) {
                errors.add(prefix + "evidenceQuote is not a verbatim substring of turn " + candidate.evidenceTurnIndex());
                continue;
            }
            int endOffset = startOffset + quoteTrimmed.length();
            String verbatimQuote = turnText.substring(startOffset, endOffset);

            if (candidate.summary() == null || candidate.summary().isBlank()
                    || candidate.explanation() == null || candidate.explanation().isBlank()) {
                errors.add(prefix + "summary and explanation must not be blank");
                continue;
            }

            BigDecimal score = candidate.rawModelScore();
            if (score != null && (score.compareTo(BigDecimal.ZERO) < 0 || score.compareTo(BigDecimal.ONE) > 0)) {
                errors.add(prefix + "rawModelScore must be within [0, 1]");
                continue;
            }

            String fingerprint = computeFingerprint(
                    callId,
                    policy.code(),
                    candidate.detectionSource().name(),
                    turn.getTurnIndex(),
                    turn.getSpeaker().name(),
                    verbatimQuote
            );

            valid.add(new ValidatedFinding(
                    callId,
                    policy.policyId(),
                    policy.policyVersionId(),
                    policy.code(),
                    policy.version(),
                    candidate.detectionSource(),
                    candidate.severity(),
                    candidate.evidenceType(),
                    truncate(candidate.summary().trim(), 300),
                    truncate(candidate.explanation().trim(), 2000),
                    score,
                    turn.getTurnIndex(),
                    turn.getSpeaker(),
                    startOffset,
                    endOffset,
                    verbatimQuote,
                    fingerprint
            ));
        }

        return new ValidationOutcome(valid, errors);
    }

    public static String computeFingerprint(
            UUID callId,
            String policyCode,
            String detectionSource,
            int turnIndex,
            String speaker,
            String quote
    ) {
        String normalizedQuote = quote.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        String canonical = callId + "|" + policyCode + "|" + detectionSource + "|"
                + turnIndex + "|" + speaker + "|" + normalizedQuote;
        return Sha256Util.sha256Hex(canonical);
    }

    private int findSubstringOffset(String turnText, String quote) {
        if (turnText == null || quote == null || quote.isEmpty()) {
            return -1;
        }
        int exact = turnText.indexOf(quote);
        if (exact >= 0) {
            return exact;
        }
        return turnText.toLowerCase(Locale.ROOT).indexOf(quote.toLowerCase(Locale.ROOT));
    }

    private String truncate(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }

    private String safeToken(String s) {
        if (s == null) {
            return "null";
        }
        String clean = s.replaceAll("[^A-Za-z0-9_\\-]", "");
        return clean.length() > 64 ? clean.substring(0, 64) : clean;
    }

    public record ValidationOutcome(List<ValidatedFinding> validFindings, List<String> errors) {
        public boolean hasErrors() {
            return !errors.isEmpty();
        }
    }
}

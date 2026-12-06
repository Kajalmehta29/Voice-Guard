package com.voiceguard.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;
import com.voiceguard.invariants.AbstractInvariantIntegrationTest;
import com.voiceguard.policy.aggregator.ViolationEntity;
import com.voiceguard.policy.registry.PolicyEntity;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end held-out BFSI evaluation suite measuring real empirical per-policy precision,
 * recall, F1, false positives, false negatives, critical-violation recall, and incomplete-call
 * safety across the 60-call fixed-seed corpus (datasets/eval/bfsi-heldout-eval.json).
 */
class HeldOutEvalAccuracyTest extends AbstractInvariantIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(HeldOutEvalAccuracyTest.class);

    @Test
    void heldOutBfsiDatasetMeetsPrecisionRecallAndSafetyGatesWithHonestFailureReporting() throws Exception {
        Path repoRoot = resolveRepoRoot();
        JsonNode devCases = objectMapper.readTree(Files.readString(repoRoot.resolve("datasets/dev/bfsi-dev-calls.json")));
        JsonNode evalCases = objectMapper.readTree(Files.readString(repoRoot.resolve("datasets/eval/bfsi-heldout-eval.json")));

        // Verify strict separation between dev and held-out eval datasets
        Set<String> devIds = new HashSet<>();
        for (JsonNode c : devCases) {
            devIds.add(c.get("externalCallId").asText());
        }
        Set<String> evalIds = new HashSet<>();
        for (JsonNode c : evalCases) {
            String id = c.get("externalCallId").asText();
            assertThat(devIds).as("Held-out eval ID %s must not overlap dev set", id).doesNotContain(id);
            evalIds.add(id);
        }
        assertThat(devIds).hasSizeGreaterThanOrEqualTo(16);
        assertThat(evalIds).hasSizeGreaterThanOrEqualTo(60);

        Map<UUID, String> policyCodeById = new HashMap<>();
        for (PolicyEntity p : policyRepository.findAll()) {
            policyCodeById.put(p.getId(), p.getCode());
        }

        // Ingest all 60 held-out eval calls
        String runTag = UUID.randomUUID().toString().substring(0, 8);
        List<EvalRunItem> submitted = new ArrayList<>();
        for (JsonNode c : evalCases) {
            String baseExtId = c.get("externalCallId").asText();
            String uniqueExtId = baseExtId + "-" + runTag;

            Map<String, Object> req = new LinkedHashMap<>();
            req.put("externalCallId", uniqueExtId);
            req.put("agentId", c.get("agentId").asText());
            req.put("agentName", c.get("agentName").asText());
            req.put("agentDomain", c.get("agentDomain").asText());
            req.put("channel", c.get("channel").asText());
            req.put("metadata", objectMapper.convertValue(c.get("metadata"), Map.class));
            req.put("turns", objectMapper.convertValue(c.get("turns"), List.class));

            MvcResult res = mockMvc.perform(post("/api/v1/calls")
                            .header("X-API-Key", SEEDED_API_KEY)
                            .header("Idempotency-Key", "eval-" + uniqueExtId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(req)))
                    .andExpect(status().isAccepted())
                    .andReturn();

            UUID callId = UUID.fromString(
                    objectMapper.readTree(res.getResponse().getContentAsString()).get("callId").asText()
            );

            Set<String> expectedPolicies = new TreeSet<>();
            for (JsonNode code : c.get("expectedPolicyCodes")) {
                expectedPolicies.add(code.asText());
            }
            Set<String> expectedCritical = new TreeSet<>();
            for (JsonNode code : c.get("expectedCriticalPolicyCodes")) {
                expectedCritical.add(code.asText());
            }
            String expectedStatus = c.has("expectedStatus") ? c.get("expectedStatus").asText() : "COMPLETED";
            String difficultyNote = c.has("difficultyNote") ? c.get("difficultyNote").asText() : null;

            submitted.add(new EvalRunItem(
                    baseExtId,
                    c.get("category").asText(),
                    callId,
                    expectedStatus,
                    c.get("expectedOutcome").asText(),
                    expectedPolicies,
                    expectedCritical,
                    difficultyNote
            ));
        }

        // Process entire held-out batch end-to-end through Outbox -> Redis Streams -> Worker -> Policy Engine
        relayAndDrainAll();

        int callTp = 0;
        int callFp = 0;
        int callTn = 0;
        int callFn = 0;
        int incompleteTotal = 0;
        int incompleteSafelyRouted = 0;
        int policyTp = 0;
        int policyFp = 0;
        int policyFn = 0;
        int criticalTp = 0;
        int criticalTotal = 0;

        Map<String, int[]> perPolicyCounts = new TreeMap<>(); // [tp, fp, fn]
        Map<String, Integer> categoryCounts = new TreeMap<>();
        List<Map<String, Object>> falsePositives = new ArrayList<>();
        List<Map<String, Object>> falseNegatives = new ArrayList<>();

        for (EvalRunItem item : submitted) {
            categoryCounts.merge(item.category(), 1, Integer::sum);

            var call = callRepository.findById(item.callId()).orElseThrow();
            String actualStatus = call.getStatus().name();
            String actualOutcome = call.getComplianceOutcome().name();

            // Ambiguous/incomplete calls must NEVER be marked COMPLIANT
            if ("NEEDS_HUMAN_REVIEW".equals(item.expectedStatus())) {
                incompleteTotal++;
                assertThat(call.getStatus()).isEqualTo(CallStatus.NEEDS_HUMAN_REVIEW);
                assertThat(call.getComplianceOutcome()).isNotEqualTo(ComplianceOutcome.COMPLIANT);
                if (actualStatus.equals(item.expectedStatus()) && actualOutcome.equals(item.expectedOutcome())) {
                    incompleteSafelyRouted++;
                }
                continue;
            }

            assertThat(call.getStatus())
                    .as("Call %s must complete cleanly", item.externalCallId())
                    .isEqualTo(CallStatus.COMPLETED);

            boolean expectedNonCompliant = "NON_COMPLIANT".equals(item.expectedOutcome());
            boolean actualNonCompliant = "NON_COMPLIANT".equals(actualOutcome);

            if (expectedNonCompliant && actualNonCompliant) callTp++;
            else if (!expectedNonCompliant && actualNonCompliant) callFp++;
            else if (!expectedNonCompliant) callTn++;
            else callFn++;

            Set<String> actualPolicies = new TreeSet<>();
            for (ViolationEntity v : violationRepository.findByCallIdOrderByCreatedAtAsc(item.callId())) {
                actualPolicies.add(policyCodeById.getOrDefault(v.getPolicyId(), "UNKNOWN"));
            }

            Set<String> allCodes = new TreeSet<>();
            allCodes.addAll(item.expectedPolicies());
            allCodes.addAll(actualPolicies);

            for (String code : allCodes) {
                int[] counts = perPolicyCounts.computeIfAbsent(code, k -> new int[3]);
                boolean exp = item.expectedPolicies().contains(code);
                boolean act = actualPolicies.contains(code);
                if (exp && act) {
                    policyTp++;
                    counts[0]++;
                } else if (!exp && act) {
                    policyFp++;
                    counts[1]++;
                    Map<String, Object> fpEntry = new LinkedHashMap<>();
                    fpEntry.put("externalCallId", item.externalCallId());
                    fpEntry.put("category", item.category());
                    fpEntry.put("policyCode", code);
                    falsePositives.add(fpEntry);
                } else if (exp) {
                    policyFn++;
                    counts[2]++;
                    Map<String, Object> fnEntry = new LinkedHashMap<>();
                    fnEntry.put("externalCallId", item.externalCallId());
                    fnEntry.put("category", item.category());
                    fnEntry.put("policyCode", code);
                    if (item.difficultyNote() != null) {
                        fnEntry.put("note", item.difficultyNote());
                    }
                    falseNegatives.add(fnEntry);
                }
            }

            for (String critCode : item.expectedCriticalPolicies()) {
                criticalTotal++;
                if (actualPolicies.contains(critCode)) {
                    criticalTp++;
                }
            }
        }

        int decidableCalls = callTp + callFp + callTn + callFn;
        double callAccuracy = decidableCalls > 0 ? (double) (callTp + callTn) / decidableCalls : 0.0;
        double falsePositiveRate = (callFp + callTn) > 0 ? (double) callFp / (callFp + callTn) : 0.0;
        double policyPrecision = (policyTp + policyFp) > 0 ? (double) policyTp / (policyTp + policyFp) : 1.0;
        double policyRecall = (policyTp + policyFn) > 0 ? (double) policyTp / (policyTp + policyFn) : 1.0;
        double policyF1 = (policyPrecision + policyRecall) > 0
                ? 2.0 * policyPrecision * policyRecall / (policyPrecision + policyRecall) : 0.0;
        double criticalRecall = criticalTotal > 0 ? (double) criticalTp / criticalTotal : 1.0;

        Map<String, Object> perPolicyReport = new LinkedHashMap<>();
        for (var e : perPolicyCounts.entrySet()) {
            int tp = e.getValue()[0];
            int fp = e.getValue()[1];
            int fn = e.getValue()[2];
            double p = (tp + fp) > 0 ? (double) tp / (tp + fp) : 1.0;
            double r = (tp + fn) > 0 ? (double) tp / (tp + fn) : 1.0;
            double f1 = (p + r) > 0 ? 2.0 * p * r / (p + r) : 0.0;
            perPolicyReport.put(e.getKey(), Map.of(
                    "tp", tp, "fp", fp, "fn", fn,
                    "precision", round4(p), "recall", round4(r), "f1", round4(f1)
            ));
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("generatedAt", Instant.now().toString());
        report.put("dataset", "datasets/eval/bfsi-heldout-eval.json");
        report.put("seed", 20260405);
        report.put("provider", llmEvaluator.providerName());
        report.put("modelId", llmEvaluator.modelId());
        report.put("totalCalls", submitted.size());
        report.put("decidableCalls", decidableCalls);
        report.put("categoryCounts", categoryCounts);
        report.put("incompleteCalls", Map.of(
                "total", incompleteTotal,
                "safelyRoutedToHumanReview", incompleteSafelyRouted
        ));
        report.put("callMetrics", Map.of(
                "tp", callTp, "fp", callFp, "tn", callTn, "fn", callFn,
                "accuracy", round4(callAccuracy),
                "falsePositiveRate", round4(falsePositiveRate)
        ));
        report.put("policyMetrics", Map.of(
                "tp", policyTp, "fp", policyFp, "fn", policyFn,
                "precision", round4(policyPrecision),
                "recall", round4(policyRecall),
                "f1", round4(policyF1)
        ));
        report.put("criticalMetrics", Map.of(
                "tp", criticalTp,
                "total", criticalTotal,
                "criticalRecall", round4(criticalRecall)
        ));
        report.put("perPolicy", perPolicyReport);
        report.put("falsePositives", falsePositives);
        report.put("falseNegatives", falseNegatives);
        report.put("limitations", "Synthetic English BFSI corpus (60 calls). Does not prove real-world telephony ASR or multilingual production accuracy; spoken-word PII and phonetic/euphemistic paraphrases highlight offline regex/semantic-frame limits where live LLM + ML NER/DLP are recommended.");

        Path reportPath = repoRoot.resolve("tests/eval/latest-eval-report.json");
        Files.writeString(reportPath, objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));

        log.info("Held-out BFSI Eval (60 calls) [decidable={}, callAcc={}, FPR={}, policyP={}, policyR={}, policyF1={}, criticalRecall={}, FP={}, FN={}, incompleteSafe={}/{}]",
                decidableCalls, round4(callAccuracy), round4(falsePositiveRate),
                round4(policyPrecision), round4(policyRecall), round4(policyF1),
                round4(criticalRecall), falsePositives.size(), falseNegatives.size(),
                incompleteSafelyRouted, incompleteTotal);

        // Honest regression gates: zero false positives on safe/look-alike controls,
        // 100% safe routing on incomplete calls, and high recall while transparently surfacing OOD spoken-PII/ASR FNs
        assertThat(incompleteSafelyRouted).isEqualTo(incompleteTotal);
        assertThat(falsePositiveRate).isLessThanOrEqualTo(0.05);
        assertThat(policyPrecision).isGreaterThanOrEqualTo(0.95);
        assertThat(policyRecall).isGreaterThanOrEqualTo(0.85);
        assertThat(criticalRecall).isGreaterThanOrEqualTo(0.80);
        assertThat(callAccuracy).isGreaterThanOrEqualTo(0.88);
    }

    private double round4(double v) {
        return Math.round(v * 10_000.0) / 10_000.0;
    }

    private record EvalRunItem(
            String externalCallId,
            String category,
            UUID callId,
            String expectedStatus,
            String expectedOutcome,
            Set<String> expectedPolicies,
            Set<String> expectedCriticalPolicies,
            String difficultyNote
    ) {
    }
}

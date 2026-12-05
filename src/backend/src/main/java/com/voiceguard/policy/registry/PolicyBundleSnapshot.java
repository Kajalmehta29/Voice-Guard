package com.voiceguard.policy.registry;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Immutable point-in-time snapshot of all active policy versions evaluated in an audit execution.
 */
public record PolicyBundleSnapshot(
        List<ActivePolicySnapshot> policies,
        String bundleSha256,
        List<Map<String, Object>> snapshotJson
) {
    public Optional<ActivePolicySnapshot> findByCode(String code) {
        if (code == null) {
            return Optional.empty();
        }
        return policies.stream().filter(p -> p.code().equals(code)).findFirst();
    }

    public Map<String, ActivePolicySnapshot> byCodeMap() {
        return policies.stream().collect(Collectors.toUnmodifiableMap(ActivePolicySnapshot::code, p -> p));
    }

    public record ActivePolicySnapshot(
            UUID policyId,
            UUID policyVersionId,
            String code,
            int version,
            String name,
            String category,
            PolicySeverity severity,
            TargetSpeaker targetSpeaker,
            EvaluationMode evaluationMode,
            Map<String, Object> ruleConfigJson,
            String configSha256
    ) {
    }
}

package com.voiceguard.policy.registry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.voiceguard.common.ApiException;
import com.voiceguard.common.Sha256Util;
import com.voiceguard.common.audit.AuditLogService;
import com.voiceguard.security.AuthenticatedUser;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class PolicyRegistryService {

    private final PolicyRepository policyRepository;
    private final PolicyVersionRepository versionRepository;
    private final AuditLogService auditLogService;
    private final ObjectMapper canonicalMapper;

    public PolicyRegistryService(
            PolicyRepository policyRepository,
            PolicyVersionRepository versionRepository,
            AuditLogService auditLogService,
            ObjectMapper objectMapper
    ) {
        this.policyRepository = policyRepository;
        this.versionRepository = versionRepository;
        this.auditLogService = auditLogService;
        this.canonicalMapper = objectMapper.copy()
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    @Transactional(readOnly = true)
    public List<PolicyDto> listPolicies(boolean activeOnly) {
        List<PolicyEntity> policies = activeOnly
                ? policyRepository.findByActiveTrueOrderByCodeAsc()
                : policyRepository.findAllByOrderByCodeAsc();
        List<PolicyDto> result = new ArrayList<>(policies.size());
        for (PolicyEntity policy : policies) {
            PolicyVersionEntity latest = versionRepository
                    .findByPolicyIdAndVersion(policy.getId(), policy.getCurrentVersion())
                    .orElseThrow(() -> new IllegalStateException("Missing policy version for policy " + policy.getCode()));
            result.add(toDto(policy, latest));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public PolicyBundleSnapshot loadActivePolicyBundle() {
        List<PolicyEntity> activePolicies = policyRepository.findByActiveTrueOrderByCodeAsc();
        List<PolicyBundleSnapshot.ActivePolicySnapshot> snapshots = new ArrayList<>(activePolicies.size());
        List<Map<String, Object>> snapshotEntries = new ArrayList<>(activePolicies.size());

        for (PolicyEntity policy : activePolicies) {
            PolicyVersionEntity ver = versionRepository
                    .findByPolicyIdAndVersion(policy.getId(), policy.getCurrentVersion())
                    .orElseThrow(() -> new IllegalStateException("Missing current version for policy " + policy.getCode()));

            snapshots.add(new PolicyBundleSnapshot.ActivePolicySnapshot(
                    policy.getId(),
                    ver.getId(),
                    policy.getCode(),
                    ver.getVersion(),
                    ver.getName(),
                    ver.getCategory(),
                    ver.getSeverity(),
                    ver.getTargetSpeaker(),
                    ver.getEvaluationMode(),
                    ver.getRuleConfigJson(),
                    ver.getConfigSha256()
            ));

            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("policyId", policy.getId().toString());
            entry.put("policyVersionId", ver.getId().toString());
            entry.put("code", policy.getCode());
            entry.put("version", ver.getVersion());
            entry.put("severity", ver.getSeverity().name());
            entry.put("targetSpeaker", ver.getTargetSpeaker().name());
            entry.put("evaluationMode", ver.getEvaluationMode().name());
            entry.put("configSha256", ver.getConfigSha256());
            snapshotEntries.add(entry);
        }

        String bundleSha256 = Sha256Util.sha256Hex(toCanonicalJson(snapshotEntries));
        return new PolicyBundleSnapshot(
                Collections.unmodifiableList(snapshots),
                bundleSha256,
                Collections.unmodifiableList(snapshotEntries)
        );
    }

    @Transactional
    public PolicyDto createPolicy(CreatePolicyRequest request, AuthenticatedUser actor) {
        return createPolicyInternal(request, actor.username(), actor.role().name());
    }

    @Transactional
    public PolicyDto seedPolicyIfAbsent(CreatePolicyRequest request) {
        var existing = policyRepository.findByCode(request.code().trim());
        if (existing.isPresent()) {
            PolicyEntity entity = existing.get();
            PolicyVersionEntity ver = versionRepository
                    .findByPolicyIdAndVersion(entity.getId(), entity.getCurrentVersion())
                    .orElseThrow();
            return toDto(entity, ver);
        }
        return createPolicyInternal(request, "system-seeder", "SYSTEM");
    }

    @Transactional
    public PolicyDto updatePolicy(UUID policyId, UpdatePolicyRequest request, AuthenticatedUser actor) {
        PolicyEntity policy = policyRepository.findById(policyId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "POLICY_NOT_FOUND", "Policy not found: " + policyId));

        int prevVersion = policy.getCurrentVersion();
        int nextVersion = prevVersion + 1;
        Instant now = Instant.now();

        Map<String, Object> safeConfig = request.ruleConfig() != null ? request.ruleConfig() : Map.of();
        String configSha = computeConfigSha(
                request.name().trim(),
                request.category().trim(),
                request.severity(),
                request.targetSpeaker(),
                request.evaluationMode(),
                safeConfig
        );

        PolicyVersionEntity newVersion = new PolicyVersionEntity(
                UUID.randomUUID(),
                policy.getId(),
                nextVersion,
                request.name().trim(),
                request.category().trim(),
                request.severity(),
                request.targetSpeaker(),
                request.evaluationMode(),
                safeConfig,
                configSha,
                actor.username(),
                now
        );
        versionRepository.save(newVersion);

        policy.advanceVersion(nextVersion, now);
        policyRepository.saveAndFlush(policy);

        auditLogService.record(
                "POLICY",
                policy.getId().toString(),
                "POLICY_UPDATED",
                actor.username(),
                actor.role().name(),
                Map.of("code", policy.getCode(), "version", prevVersion),
                Map.of("code", policy.getCode(), "version", nextVersion, "configSha256", configSha)
        );

        return toDto(policy, newVersion);
    }

    @Transactional
    public PolicyDto updateStatus(UUID policyId, boolean active, AuthenticatedUser actor) {
        PolicyEntity policy = policyRepository.findById(policyId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "POLICY_NOT_FOUND", "Policy not found: " + policyId));

        boolean previous = policy.isActive();
        policy.setActive(active, Instant.now());
        policyRepository.saveAndFlush(policy);

        auditLogService.record(
                "POLICY",
                policy.getId().toString(),
                "POLICY_STATUS_CHANGED",
                actor.username(),
                actor.role().name(),
                Map.of("code", policy.getCode(), "active", previous),
                Map.of("code", policy.getCode(), "active", active)
        );

        PolicyVersionEntity latest = versionRepository
                .findByPolicyIdAndVersion(policy.getId(), policy.getCurrentVersion())
                .orElseThrow();
        return toDto(policy, latest);
    }

    private PolicyDto createPolicyInternal(CreatePolicyRequest request, String actorId, String actorRole) {
        String code = request.code().trim();
        if (policyRepository.findByCode(code).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "POLICY_CODE_EXISTS", "Policy code already exists: " + code);
        }

        Instant now = Instant.now();
        UUID policyId = UUID.randomUUID();
        PolicyEntity policy = new PolicyEntity(policyId, code, true, 1, now, now);
        policyRepository.saveAndFlush(policy);

        Map<String, Object> safeConfig = request.ruleConfig() != null ? request.ruleConfig() : Map.of();
        String configSha = computeConfigSha(
                request.name().trim(),
                request.category().trim(),
                request.severity(),
                request.targetSpeaker(),
                request.evaluationMode(),
                safeConfig
        );

        PolicyVersionEntity version = new PolicyVersionEntity(
                UUID.randomUUID(),
                policyId,
                1,
                request.name().trim(),
                request.category().trim(),
                request.severity(),
                request.targetSpeaker(),
                request.evaluationMode(),
                safeConfig,
                configSha,
                actorId,
                now
        );
        versionRepository.save(version);

        auditLogService.record(
                "POLICY",
                policyId.toString(),
                "POLICY_CREATED",
                actorId,
                actorRole,
                null,
                Map.of("code", code, "version", 1, "severity", request.severity().name(), "configSha256", configSha)
        );

        return toDto(policy, version);
    }

    private String computeConfigSha(
            String name,
            String category,
            PolicySeverity severity,
            TargetSpeaker targetSpeaker,
            EvaluationMode evaluationMode,
            Map<String, Object> ruleConfig
    ) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("name", name);
        doc.put("category", category);
        doc.put("severity", severity.name());
        doc.put("targetSpeaker", targetSpeaker.name());
        doc.put("evaluationMode", evaluationMode.name());
        doc.put("ruleConfig", ruleConfig);
        return Sha256Util.sha256Hex(toCanonicalJson(doc));
    }

    private String toCanonicalJson(Object value) {
        try {
            return canonicalMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize canonical policy config", ex);
        }
    }

    private PolicyDto toDto(PolicyEntity policy, PolicyVersionEntity version) {
        return new PolicyDto(
                policy.getId(),
                version.getId(),
                policy.getCode(),
                policy.isActive(),
                version.getVersion(),
                version.getName(),
                version.getCategory(),
                version.getSeverity(),
                version.getTargetSpeaker(),
                version.getEvaluationMode(),
                version.getRuleConfigJson(),
                version.getConfigSha256(),
                policy.getCreatedAt(),
                policy.getUpdatedAt()
        );
    }

    public record CreatePolicyRequest(
            @NotBlank @Size(max = 64) @Pattern(regexp = "^[A-Z0-9_\\-]+$", message = "code must be uppercase alphanumeric with underscores or hyphens")
            String code,
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Size(max = 100) String category,
            @NotNull PolicySeverity severity,
            @NotNull TargetSpeaker targetSpeaker,
            @NotNull EvaluationMode evaluationMode,
            @NotNull Map<String, Object> ruleConfig
    ) {
    }

    public record UpdatePolicyRequest(
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Size(max = 100) String category,
            @NotNull PolicySeverity severity,
            @NotNull TargetSpeaker targetSpeaker,
            @NotNull EvaluationMode evaluationMode,
            @NotNull Map<String, Object> ruleConfig
    ) {
    }

    public record PolicyDto(
            UUID id,
            UUID policyVersionId,
            String code,
            boolean active,
            int version,
            String name,
            String category,
            PolicySeverity severity,
            TargetSpeaker targetSpeaker,
            EvaluationMode evaluationMode,
            Map<String, Object> ruleConfig,
            String configSha256,
            Instant createdAt,
            Instant updatedAt
    ) {
    }
}

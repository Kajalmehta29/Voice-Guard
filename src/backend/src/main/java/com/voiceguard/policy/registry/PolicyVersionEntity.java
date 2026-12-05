package com.voiceguard.policy.registry;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Immutable append-only policy version snapshot. Protected against UPDATE/DELETE by PostgreSQL trigger.
 */
@Entity
@Table(name = "policy_versions")
public class PolicyVersionEntity {

    @Id
    private UUID id;

    @Column(name = "policy_id", nullable = false)
    private UUID policyId;

    @Column(name = "version", nullable = false)
    private int version;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "category", nullable = false, length = 100)
    private String category;

    @Enumerated(EnumType.STRING)
    @Column(name = "severity", nullable = false, length = 20)
    private PolicySeverity severity;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_speaker", nullable = false, length = 20)
    private TargetSpeaker targetSpeaker;

    @Enumerated(EnumType.STRING)
    @Column(name = "evaluation_mode", nullable = false, length = 30)
    private EvaluationMode evaluationMode;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "rule_config_json", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> ruleConfigJson;

    @Column(name = "config_sha256", nullable = false, length = 64)
    private String configSha256;

    @Column(name = "created_by", nullable = false, length = 150)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PolicyVersionEntity() {
    }

    public PolicyVersionEntity(
            UUID id,
            UUID policyId,
            int version,
            String name,
            String category,
            PolicySeverity severity,
            TargetSpeaker targetSpeaker,
            EvaluationMode evaluationMode,
            Map<String, Object> ruleConfigJson,
            String configSha256,
            String createdBy,
            Instant createdAt
    ) {
        this.id = id;
        this.policyId = policyId;
        this.version = version;
        this.name = name;
        this.category = category;
        this.severity = severity;
        this.targetSpeaker = targetSpeaker;
        this.evaluationMode = evaluationMode;
        this.ruleConfigJson = ruleConfigJson;
        this.configSha256 = configSha256;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getPolicyId() {
        return policyId;
    }

    public int getVersion() {
        return version;
    }

    public String getName() {
        return name;
    }

    public String getCategory() {
        return category;
    }

    public PolicySeverity getSeverity() {
        return severity;
    }

    public TargetSpeaker getTargetSpeaker() {
        return targetSpeaker;
    }

    public EvaluationMode getEvaluationMode() {
        return evaluationMode;
    }

    public Map<String, Object> getRuleConfigJson() {
        return ruleConfigJson;
    }

    public String getConfigSha256() {
        return configSha256;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}

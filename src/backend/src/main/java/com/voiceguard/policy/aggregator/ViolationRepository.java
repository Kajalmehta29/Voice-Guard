package com.voiceguard.policy.aggregator;

import com.voiceguard.policy.registry.PolicySeverity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ViolationRepository extends JpaRepository<ViolationEntity, UUID>, JpaSpecificationExecutor<ViolationEntity> {

    List<ViolationEntity> findByCallIdOrderByCreatedAtAsc(UUID callId);

    long countByCallId(UUID callId);

    long countBySeverity(PolicySeverity severity);

    long countByReviewStatusIn(Collection<ReviewStatus> statuses);

    List<ViolationEntity> findTop20ByOrderByCreatedAtDesc();

    @Modifying
    @Query(value = """
            INSERT INTO violations (
                id, call_id, policy_id, policy_version_id, policy_version,
                detection_source, severity, review_status, evidence_type,
                summary, explanation, raw_model_score,
                evidence_turn_index, evidence_speaker, evidence_start_offset, evidence_end_offset,
                evidence_quote, fingerprint_hash, created_at, updated_at
            )
            VALUES (
                :id, :callId, :policyId, :policyVersionId, :policyVersion,
                :detectionSource, :severity, 'OPEN', :evidenceType,
                :summary, :explanation, :rawModelScore,
                :evidenceTurnIndex, :evidenceSpeaker, :evidenceStartOffset, :evidenceEndOffset,
                :evidenceQuote, :fingerprintHash, :now, :now
            )
            ON CONFLICT (call_id, policy_id, detection_source, fingerprint_hash) DO NOTHING
            """, nativeQuery = true)
    void insertIfAbsent(
            @Param("id") UUID id,
            @Param("callId") UUID callId,
            @Param("policyId") UUID policyId,
            @Param("policyVersionId") UUID policyVersionId,
            @Param("policyVersion") int policyVersion,
            @Param("detectionSource") String detectionSource,
            @Param("severity") String severity,
            @Param("evidenceType") String evidenceType,
            @Param("summary") String summary,
            @Param("explanation") String explanation,
            @Param("rawModelScore") BigDecimal rawModelScore,
            @Param("evidenceTurnIndex") int evidenceTurnIndex,
            @Param("evidenceSpeaker") String evidenceSpeaker,
            @Param("evidenceStartOffset") Integer evidenceStartOffset,
            @Param("evidenceEndOffset") Integer evidenceEndOffset,
            @Param("evidenceQuote") String evidenceQuote,
            @Param("fingerprintHash") String fingerprintHash,
            @Param("now") Instant now
    );
}

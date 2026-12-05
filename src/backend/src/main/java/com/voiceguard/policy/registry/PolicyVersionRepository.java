package com.voiceguard.policy.registry;

import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Append-only Spring Data repository for policy_versions (no update/delete exposed).
 */
public interface PolicyVersionRepository extends Repository<PolicyVersionEntity, UUID> {

    PolicyVersionEntity save(PolicyVersionEntity entity);

    Optional<PolicyVersionEntity> findByPolicyIdAndVersion(UUID policyId, int version);

    List<PolicyVersionEntity> findByPolicyIdOrderByVersionDesc(UUID policyId);
}

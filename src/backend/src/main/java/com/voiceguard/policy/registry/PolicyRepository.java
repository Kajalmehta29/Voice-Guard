package com.voiceguard.policy.registry;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PolicyRepository extends JpaRepository<PolicyEntity, UUID> {

    Optional<PolicyEntity> findByCode(String code);

    List<PolicyEntity> findByActiveTrueOrderByCodeAsc();

    List<PolicyEntity> findAllByOrderByCodeAsc();
}

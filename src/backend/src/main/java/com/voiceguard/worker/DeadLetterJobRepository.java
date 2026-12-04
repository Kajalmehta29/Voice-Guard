package com.voiceguard.worker;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface DeadLetterJobRepository extends JpaRepository<DeadLetterJobEntity, UUID> {

    Page<DeadLetterJobEntity> findByStatusOrderByCreatedAtDesc(DeadLetterStatus status, Pageable pageable);

    Page<DeadLetterJobEntity> findAllByOrderByCreatedAtDesc(Pageable pageable);

    List<DeadLetterJobEntity> findByCallIdOrderByCreatedAtDesc(UUID callId);

    long countByStatus(DeadLetterStatus status);
}

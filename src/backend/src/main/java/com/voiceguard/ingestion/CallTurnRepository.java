package com.voiceguard.ingestion;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CallTurnRepository extends JpaRepository<CallTurnEntity, UUID> {

    List<CallTurnEntity> findByCallIdOrderByTurnIndexAsc(UUID callId);
}

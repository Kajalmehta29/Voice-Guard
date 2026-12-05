package com.voiceguard.ingestion;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CallTurnRepository extends JpaRepository<CallTurnEntity, UUID> {

    List<CallTurnEntity> findByCallIdOrderByTurnIndexAsc(UUID callId);

    Optional<CallTurnEntity> findByCallIdAndTurnIndex(UUID callId, int turnIndex);

    @Modifying
    @Query("UPDATE CallTurnEntity t SET t.rawText = NULL WHERE t.callId IN :callIds AND t.rawText IS NOT NULL")
    int purgeRawTextByCallIds(@Param("callIds") Collection<UUID> callIds);
}
